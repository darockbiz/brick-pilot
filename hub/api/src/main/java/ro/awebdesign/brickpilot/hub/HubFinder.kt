package ro.awebdesign.brickpilot.hub

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Caută hubul tipului cerut. Scanează fără filtru (hubul CaDA nu își anunță serviciul, doar numele)
 * și lasă fiecare HubType să recunoască reclama.
 */
@SuppressLint("MissingPermission")
class HubFinder(context: Context) {

    interface Listener {
        fun onHubFound(device: BluetoothDevice, type: HubType, name: String)
        fun onFindFailed(message: String)
    }

    private val adapter = (context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private val main = Handler(Looper.getMainLooper())
    private var listener: Listener? = null
    private var want: HubType? = null

    @Volatile var isScanning = false
        private set

    fun start(want: HubType, listener: Listener) {
        if (isScanning) return
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null || !adapter.isEnabled) {
            listener.onFindFailed("Bluetooth unavailable or turned off")
            return
        }
        this.want = want
        this.listener = listener
        isScanning = true
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, callback)
        main.postDelayed(timeout, SCAN_TIMEOUT_MS)
    }

    fun stop() {
        if (!isScanning) return
        isScanning = false
        main.removeCallbacks(timeout)
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
    }

    private val timeout = Runnable {
        if (!isScanning) return@Runnable
        stop()
        listener?.onFindFailed(want?.notFoundHint ?: "Hub not found")
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val type = want ?: return
            val record = result.scanRecord ?: return
            val name = record.deviceName ?: result.device.name ?: ""
            if (!type.matches(record.serviceUuids.orEmpty(), name)) return
            main.post {
                if (!isScanning) return@post
                stop()
                listener?.onHubFound(result.device, type, name.ifEmpty { result.device.address })
            }
        }

        override fun onScanFailed(errorCode: Int) {
            main.post {
                isScanning = false
                main.removeCallbacks(timeout)
                listener?.onFindFailed("Scan failed (code $errorCode)")
            }
        }
    }

    companion object {
        private const val SCAN_TIMEOUT_MS = 20_000L
    }
}
