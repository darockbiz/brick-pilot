package ro.awebdesign.brickpilot.hub.cada

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import ro.awebdesign.brickpilot.hub.HubType
import ro.awebdesign.brickpilot.hub.MotorHub
import ro.awebdesign.brickpilot.hub.MotorHub.State
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Legătura BLE cu hubul CaDA cu două motoare integrate (se anunță ca „CaDA PAIR xxxx”).
 * Doar tipul 1: motorul 1 e stânga (A), motorul 2 e dreapta (B).
 *
 * Protocolul a fost capturat din aplicația oficială CaDA (jurnal HCI Android, 2026-11-05):
 * comenzile se scriu fără răspuns în caracteristica FFF2, hubul confirmă pe FFF1.
 *   motoare: 33 49 F0 <m1> F0 <m2> FF×8 <sumă> CC, cu 0x80 = oprit, 0xFF / 0x00 = maxim înainte / înapoi
 *   lumini:  33 50 03 01 00 <0|1> 04 01 00 <0|1> <sumă> CC
 * <sumă> = suma octeților dintre 0x33 și ea, modulo 256.
 */
@SuppressLint("MissingPermission")
class CadaHubController(context: Context, private val listener: MotorHub.Listener) : MotorHub {

    override val type: HubType get() = CadaHubType

    private val appContext = context.applicationContext
    private val adapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private val thread = HandlerThread("cada-ble").apply { start() }
    private val ble = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    // Accesate doar pe thread-ul ble
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var inFlight = false
    // Doar ultima comandă contează: una pentru motoare, una pentru lumini
    private var pendingMotors: ByteArray? = null
    private var pendingLights: ByteArray? = null

    private val lock = Any()
    @Volatile override var state = State.IDLE
        private set
    private var armed = false
    private var motorsActive = false
    private var lastCommandMs = 0L
    private var lastSentMs = 0L
    private var lastA: Int? = null
    private var lastB: Int? = null
    private var lightsOn: Boolean? = null

    override val isReady get() = state == State.READY
    override val isBluetoothEnabled get() = adapter?.isEnabled == true

    // ---------------- API public ----------------

    override fun connectTo(device: BluetoothDevice) {
        ble.post {
            if (state == State.CONNECTING || isReady) return@post
            setState(State.CONNECTING, "Connecting to the CaDA hub ${device.address}")
            gatt = device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        }
    }

    override fun arm() = synchronized(lock) {
        armed = true
        lastCommandMs = SystemClock.uptimeMillis()
    }

    override fun setMotors(speedA: Int, speedB: Int) = synchronized(lock) {
        if (!armed || !isReady) return@synchronized
        lastCommandMs = SystemClock.uptimeMillis()
        motorsActive = speedA != 0 || speedB != 0
        val a = motorByte(speedA)
        val b = motorByte(speedB)
        // Trimitem schimbările; aceeași comandă se repetă din când în când în watchdog
        if (a == lastA && b == lastB) return@synchronized
        lastA = a
        lastB = b
        Log.d(TAG, "CaDA motors: stânga $speedA -> %02X, dreapta $speedB -> %02X".format(a, b))
        sendMotors(motorsFrame(a, b))
    }

    override fun emergencyBrake() = synchronized(lock) {
        armed = false
        motorsActive = false
        lastA = MOTOR_STOP
        lastB = MOTOR_STOP
        lastCommandMs = SystemClock.uptimeMillis()
        sendMotors(STOP_FRAME)
    }

    /** Hubul CaDA nu are LED colorat: albastru (mers autonom) aprinde luminile, restul le stinge. */
    override fun setLed(color: MotorHub.Led) {
        val on = color == MotorHub.Led.BLUE
        ble.post {
            if (!isReady || lightsOn == on) return@post
            lightsOn = on
            pendingLights = lightsFrame(on)
            pump()
        }
    }

    override fun disconnect() {
        emergencyBrake()
        setLed(MotorHub.Led.OFF)
        ble.postDelayed({
            val g = gatt ?: return@postDelayed
            g.disconnect()
            ble.postDelayed({ if (gatt === g) onDisconnected(g, "Disconnected") }, 1000)
        }, 200)
    }

    override fun close() {
        synchronized(lock) { armed = false }
        ble.post {
            ble.removeCallbacksAndMessages(null)
            gatt?.disconnect()
            gatt?.close()
            gatt = null
            writeChar = null
            thread.quitSafely()
        }
    }

    private fun sendMotors(frame: ByteArray) {
        ble.post {
            if (!isReady) return@post
            pendingMotors = frame
            pump()
        }
    }

    // ---------------- GATT ----------------

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            ble.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    if (gatt === g) onDisconnected(g, "Hub disconnected (status $status)") else g.close()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            ble.post {
                val service = g.getService(SERVICE_UUID)
                val write = service?.getCharacteristic(WRITE_UUID)
                if (write == null) {
                    setState(State.FAILED, "Not a CaDA motor hub (service FFF0 missing)")
                    g.disconnect()
                    return@post
                }
                writeChar = write
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                // Ca aplicația oficială: notificările pe FFF1 (confirmări și starea hubului)
                val notify = service.getCharacteristic(NOTIFY_UUID)
                val cccd = notify?.getDescriptor(CCCD_UUID)
                if (notify != null && cccd != null) {
                    g.setCharacteristicNotification(notify, true)
                    inFlight = true
                    if (!writeDescriptor(g, cccd)) {
                        inFlight = false
                        onReady()
                    } else {
                        ble.postDelayed({ if (gatt === g && !isReady) { inFlight = false; onReady() } }, 1000)
                    }
                } else {
                    onReady()
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            ble.post {
                inFlight = false
                onReady()
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            ble.post {
                inFlight = false
                ble.removeCallbacks(writeTimeout)
                pump()
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            Log.v(TAG, "CaDA: ${value.joinToString(" ") { "%02x".format(it) }}")
        }
    }

    private fun onReady() {
        if (isReady) return
        synchronized(lock) {
            lastA = MOTOR_STOP
            lastB = MOTOR_STOP
        }
        lightsOn = null
        setState(State.READY, "Connected (CaDA)")
        // Motoarele sunt în hub: le arătăm ca porturile A și B
        main.post {
            listener.onPortAttached(MotorHub.PORT_A, 0, true)
            listener.onPortAttached(MotorHub.PORT_B, 0, true)
        }
        pendingMotors = STOP_FRAME
        pump()
        ble.postDelayed(watchdog, WATCHDOG_TICK_MS)
    }

    private fun onDisconnected(g: BluetoothGatt, message: String) {
        synchronized(lock) { armed = false; motorsActive = false; lastA = null; lastB = null }
        g.close()
        gatt = null
        writeChar = null
        pendingMotors = null
        pendingLights = null
        inFlight = false
        ble.removeCallbacks(watchdog)
        ble.removeCallbacks(writeTimeout)
        setState(State.DISCONNECTED, message)
    }

    // ---------------- Scrieri ----------------

    private fun pump() {
        if (inFlight) return
        val g = gatt ?: return
        val ch = writeChar ?: return
        // Motoarele au prioritate față de lumini
        val data = pendingMotors ?: pendingLights ?: return
        val isMotors = pendingMotors != null
        inFlight = true
        if (writeCharacteristic(g, ch, data)) {
            if (isMotors) pendingMotors = null else pendingLights = null
            lastSentMs = SystemClock.uptimeMillis()
            ble.postDelayed(writeTimeout, WRITE_TIMEOUT_MS)
        } else {
            inFlight = false
            ble.postDelayed({ pump() }, 5)
        }
    }

    // Unele telefoane nu confirmă scrierile fără răspuns; nu blocăm coada
    private val writeTimeout = Runnable {
        inFlight = false
        pump()
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!isReady) return
            val now = SystemClock.uptimeMillis()
            val frame = synchronized(lock) {
                when {
                    // Bucla de comandă s-a oprit: frânăm
                    motorsActive && now - lastCommandMs > WATCHDOG_MS -> {
                        Log.w(TAG, "CaDA watchdog: nicio comandă de $WATCHDOG_MS ms, opresc motoarele")
                        motorsActive = false
                        lastA = MOTOR_STOP
                        lastB = MOTOR_STOP
                        STOP_FRAME
                    }
                    // Repetăm comanda curentă, ca o scriere pierdută să nu lase mașina pe loc sau în mers
                    motorsActive && now - lastSentMs > RESEND_MS -> motorsFrame(lastA ?: MOTOR_STOP, lastB ?: MOTOR_STOP)
                    else -> null
                }
            }
            if (frame != null && pendingMotors == null) {
                pendingMotors = frame
                pump()
            }
            ble.postDelayed(this, WATCHDOG_TICK_MS)
        }
    }

    private fun writeCharacteristic(g: BluetoothGatt, ch: BluetoothGattCharacteristic, data: ByteArray): Boolean {
        val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, data, type) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                ch.writeType = type
                ch.value = data
                g.writeCharacteristic(ch)
            }
        }
    }

    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor): Boolean {
        val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                d.value = value
                g.writeDescriptor(d)
            }
        }
    }

    private fun setState(s: State, msg: String) {
        state = s
        Log.i(TAG, "CaDA hub: $s $msg")
        main.post { listener.onStateChanged(s, msg) }
    }

    companion object {
        private const val TAG = "BrickPilot"

        val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val NOTIFY_UUID: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val WRITE_UUID: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val MOTOR_STOP = 0x80

        // Sub ~60 % din valoare motoarele nu se învârt; orice viteză nenulă pornește de aici
        const val MOTOR_START = 0.60f

        // Comanda de la care puterea începe să crească, respectiv de la care e maximă
        const val SPEED_LOW = 14
        const val SPEED_HIGH = 70

        private const val WRITE_TIMEOUT_MS = 25L
        private const val WATCHDOG_MS = 400L
        private const val WATCHDOG_TICK_MS = 50L
        private const val RESEND_MS = 250L

        val STOP_FRAME: ByteArray = motorsFrame(MOTOR_STOP, MOTOR_STOP)

        fun isCadaName(name: String) = name.startsWith("CaDA", ignoreCase = true)

        /**
         * Viteza -100..100 -> octetul motorului. 0 = 0x80 (oprit); restul se întinde peste zona utilă
         * MOTOR_START..100 %. Sliderul de viteză dă comenzi cam între SPEED_LOW și SPEED_HIGH, deci
         * acoperă toată zona; pe tot intervalul 0..100 ar fi schimbat puterea doar cu câteva procente.
         */
        fun motorByte(speed: Int): Int {
            val s = speed.coerceIn(-100, 100)
            if (s == 0) return MOTOR_STOP
            val span = ((abs(s) - SPEED_LOW).toFloat() / (SPEED_HIGH - SPEED_LOW)).coerceIn(0f, 1f)
            val level = MOTOR_START + (1f - MOTOR_START) * span
            val raw = if (s > 0) MOTOR_STOP + level * 0x7F else MOTOR_STOP - level * 0x80
            return raw.roundToInt().coerceIn(0, 255)
        }

        fun motorsFrame(m1: Int, m2: Int): ByteArray =
            frame(intArrayOf(0x49, 0xF0, m1 and 0xFF, 0xF0, m2 and 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF))

        fun lightsFrame(on: Boolean): ByteArray {
            val v = if (on) 1 else 0
            return frame(intArrayOf(0x50, 0x03, 0x01, 0x00, v, 0x04, 0x01, 0x00, v))
        }

        private fun frame(body: IntArray): ByteArray {
            val out = ByteArray(body.size + 3)
            out[0] = 0x33
            body.forEachIndexed { i, b -> out[i + 1] = b.toByte() }
            out[body.size + 1] = (body.sum() and 0xFF).toByte()
            out[body.size + 2] = 0xCC.toByte()
            return out
        }
    }
}
