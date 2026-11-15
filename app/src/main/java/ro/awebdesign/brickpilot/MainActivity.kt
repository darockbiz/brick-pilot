package ro.awebdesign.brickpilot

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.camera2.CaptureRequest
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.opencv.android.OpenCVLoader
import ro.awebdesign.brickpilot.databinding.ActivityMainBinding
import ro.awebdesign.brickpilot.drive.Drive
import ro.awebdesign.brickpilot.drive.Drivetrain
import ro.awebdesign.brickpilot.drive.SteeringCalibrator
import ro.awebdesign.brickpilot.drive.SteeringRange
import ro.awebdesign.brickpilot.drive.LineRecovery
import ro.awebdesign.brickpilot.drive.Move
import ro.awebdesign.brickpilot.hub.HubFinder
import ro.awebdesign.brickpilot.hub.HubType
import ro.awebdesign.brickpilot.hub.MotorHub
import ro.awebdesign.brickpilot.hub.cada.CadaHubType
import ro.awebdesign.brickpilot.hub.cada.TrackMixer
import ro.awebdesign.brickpilot.hub.lego.LegoHubController
import ro.awebdesign.brickpilot.pilot.avoid.Avoider
import ro.awebdesign.brickpilot.pilot.line.LineFollower
import ro.awebdesign.brickpilot.pilot.line.LineSteerController
import ro.awebdesign.brickpilot.pilot.target.ObjectFollower
import ro.awebdesign.brickpilot.vision.floor.FloorAnalyzer
import ro.awebdesign.brickpilot.vision.floor.FloorResult
import ro.awebdesign.brickpilot.vision.line.LineDetector
import ro.awebdesign.brickpilot.vision.line.LineResult
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), MotorHub.Listener, HubFinder.Listener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: SharedPreferences
    private lateinit var legoHub: LegoHubController
    private lateinit var cadaHub: MotorHub
    private lateinit var finder: HubFinder
    // Tipul 1 merge cu hubul LEGO sau cu hubul CaDA; la CONNECT se vede care e. Tipul 2 doar cu LEGO
    @Volatile private var useCada = false
    // Hubul CaDA pe o șenilată (rotire pe loc, TrackMixer) sau pe o mașină cu două roți motoare și o roată
    // liberă (urmărire diferențială lină, ca tipul 1). Pe roți, logica de șenilată rotea robotul necontrolat
    // CaDA C8300x e o singură mașină: șenilata. Nu mai există varianta pe roți
    private val cadaTracked = true
    private val tracks get() = useCada && cadaTracked
    private val hub: MotorHub get() = if (useCada) cadaHub else legoHub
    private lateinit var analyzer: FloorAnalyzer
    private lateinit var lineDetector: LineDetector
    private val avoider = Avoider()
    private val lineFollower = LineFollower()
    private val lineSteer = LineSteerController()
    private val objectFollower = ObjectFollower()

    enum class DriveMode { AVOID, LINE, FOLLOW, REMOTE }

    @Volatile private var driveMode = DriveMode.LINE
    @Volatile private var vehicleType = Drivetrain.VehicleType.DIFFERENTIAL
    // Tipul 2 pornește doar după ce direcția e calibrată
    @Volatile private var steeringRange: SteeringRange? = null
    @Volatile private var steerGain = Drivetrain.DEFAULT_STEER_GAIN
    @Volatile private var speedFactor = 1f
    @Volatile private var turnFactor = 1f
    private val trackMixer = TrackMixer()
    // Șenilata: pașii parcurși, ca vitezele șenilelor (stânga, dreapta), pentru întoarcerea pe linie
    private val trackRecovery = LineRecovery(LineRecovery.Kind.TRACKS)
    // Giroscopul telefonului: cât s-a rotit robotul, ca rotirile pe loc să se oprească la unghiul dorit
    private lateinit var yawSensor: YawSensor
    private var steerText = ""
    private val uiHandler = Handler(Looper.getMainLooper())
    private val calibrator = SteeringCalibrator(CalibrationOutput())
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val autonomous = AtomicBoolean(false)
    @Volatile private var invertA = true
    @Volatile private var invertB = false
    @Volatile private var lastFree = FloatArray(3)
    @Volatile private var lastRef = FloatArray(3)
    @Volatile private var lastLinePos = Float.NaN
    @Volatile private var lastTargetFound = false
    private var cameraStarted = false
    // Telecomanda a închis camera; la ieșirea din ea o pornim din nou
    private var cameraStoppedForRemote = false
    private var previewUseCase: Preview? = null
    private var analysisUseCase: ImageAnalysis? = null
    private var lastStatusMs = 0L

    private var hubText = "Hub: disconnected"
    // Porturile pe care hubul raportează un dispozitiv conectat
    private val attachedPorts = sortedSetOf<Int>()

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onPermissionsResult() }

    private val enableBtLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (hub.isBluetoothEnabled) showPairingDialog()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Fără asta Android oprește ecranul și camera
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        // Bibliotecile native OpenCV, înainte de primul cadru
        if (!OpenCVLoader.initLocal()) Log.e(TAG, "OpenCV nu s-a încărcat")
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        legoHub = LegoHubController(this, HubEvents(cada = false))
        cadaHub = CadaHubType.create(this, HubEvents(cada = true))
        finder = HubFinder(this)
        yawSensor = YawSensor(this)
        Log.i(TAG, "Giroscop: ${if (yawSensor.available) "da" else "nu"}")
        analyzer = FloorAnalyzer(::onFrame)
        lineDetector = LineDetector(::onLineFrame)

        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, null)

        setupControls()
        applyOrientation(resources.configuration)
        updateButtons()
        renderStatus()
        requestPermissionsIfNeeded()
    }

    // Rotirea nu recreează activitatea (configChanges), deci conexiunea cu hubul rămâne;
    // doar rearanjăm controalele și spunem camerei noua orientare
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation(newConfig)
        updateRotation()
        hideSystemBars()
    }

    private fun applyOrientation(config: Configuration) {
        val portrait = config.orientation == Configuration.ORIENTATION_PORTRAIT

        // Pe verticală statusul trece sub butoanele de sus, pe toată lățimea
        binding.status.layoutParams = (binding.status.layoutParams as FrameLayout.LayoutParams).apply {
            gravity = if (portrait) Gravity.TOP or Gravity.START else Gravity.TOP or Gravity.CENTER_HORIZONTAL
            marginStart = dp(if (portrait) 8 else 186)
            marginEnd = dp(if (portrait) 8 else 186)
            topMargin = dp(if (portrait) 124 else 12)
        }

        // STOP: pe orizontală toată coloana din dreapta, pe verticală lângă START, jos
        binding.btnStop.layoutParams = (binding.btnStop.layoutParams as FrameLayout.LayoutParams).apply {
            height = if (portrait) dp(BOTTOM_BUTTON_PORTRAIT) else FrameLayout.LayoutParams.MATCH_PARENT
            gravity = if (portrait) Gravity.BOTTOM or Gravity.END else Gravity.END
            topMargin = if (portrait) 0 else dp(112)
        }
        binding.btnStart.layoutParams = (binding.btnStart.layoutParams as FrameLayout.LayoutParams).apply {
            height = dp(if (portrait) BOTTOM_BUTTON_PORTRAIT else 120)
        }

        // Sliderele: un rând pe orizontală, câte unul pe rând pe verticală
        binding.bottomBar.orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        binding.bottomBar.gravity = if (portrait) Gravity.START else Gravity.CENTER_VERTICAL
        for (group in listOf(binding.thresholdGroup, binding.speedGroup, binding.turnGroup, binding.steerGroup)) {
            group.layoutParams = LinearLayout.LayoutParams(
                if (portrait) LinearLayout.LayoutParams.MATCH_PARENT else 0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                if (portrait) 0f else 1f
            ).apply { marginStart = if (portrait || group === binding.thresholdGroup) 0 else dp(24) }
        }

        // Ecranele de alegere: cardurile unul lângă altul sau unul sub altul
        arrangeCards(binding.controllerCards, listOf(binding.cardControllerLego, binding.cardControllerCada), portrait)
        arrangeCards(binding.vehicleCards, listOf(binding.cardType1, binding.cardType2), portrait)
        if (::prefs.isInitialized) updateRemotePanel()
    }

    private fun arrangeCards(row: LinearLayout, cards: List<View>, portrait: Boolean) {
        row.orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        cards.forEachIndexed { i, card ->
            card.layoutParams = LinearLayout.LayoutParams(
                if (portrait) LinearLayout.LayoutParams.MATCH_PARENT else 0,
                if (portrait) 0 else LinearLayout.LayoutParams.MATCH_PARENT,
                1f
            ).apply {
                val gap = dp(8)
                if (portrait) {
                    if (i == 0) bottomMargin = gap else topMargin = gap
                } else {
                    if (i == 0) marginEnd = gap else marginStart = gap
                }
            }
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    override fun onResume() {
        super.onResume()
        updateRotation()
        if (!cameraStarted && driveMode != DriveMode.REMOTE && hasPermission(Manifest.permission.CAMERA)) startCamera()
        yawSensor.start()
    }

    override fun onPause() {
        super.onPause()
        yawSensor.stop()
        stopAutonomous()
        stopRemote()
    }

    override fun onDestroy() {
        super.onDestroy()
        autonomous.set(false)
        uiHandler.removeCallbacksAndMessages(null)
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        finder.stop()
        legoHub.close()
        cadaHub.close()
        cameraExecutor.shutdown()
    }

    // ---------------- UI ----------------

    private fun setupControls() {
        val thr = prefs.getInt(KEY_THRESHOLD, FloorAnalyzer.DEFAULT_THRESHOLD.toInt())
        analyzer.threshold = thr.toFloat()
        binding.threshold.progress = thr
        binding.thresholdLabel.text = getString(R.string.threshold_label, thr)
        binding.threshold.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                analyzer.threshold = value.toFloat()
                binding.thresholdLabel.text = getString(R.string.threshold_label, value)
            }

            override fun onStartTrackingTouch(sb: SeekBar) = Unit
            override fun onStopTrackingTouch(sb: SeekBar) {
                prefs.edit().putInt(KEY_THRESHOLD, sb.progress).apply()
            }
        })

        val speed = sliderPercent(KEY_SPEED_PCT, KEY_SPEED)
        speedFactor = sliderFactor(speed)
        avoider.speedFactor = speedFactor
        lineFollower.speedFactor = speedFactor
        lineSteer.speedFactor = lineSteerFactor(speed)
        objectFollower.speedFactor = speedFactor
        binding.speed.progress = speed
        binding.speedLabel.text = getString(R.string.speed_label, speed)
        binding.speed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                speedFactor = sliderFactor(value)
                avoider.speedFactor = speedFactor
                lineFollower.speedFactor = speedFactor
                lineSteer.speedFactor = lineSteerFactor(value)
                objectFollower.speedFactor = speedFactor
                binding.speedLabel.text = getString(R.string.speed_label, value)
                applyTurnFactor()
            }

            override fun onStartTrackingTouch(sb: SeekBar) = Unit
            override fun onStopTrackingTouch(sb: SeekBar) {
                prefs.edit().putInt(KEY_SPEED_PCT, sb.progress).apply()
            }
        })

        // Viteza de viraj, separată de cea de mers: depinde de ampatament. Doar la tipul 1
        val turnSpeed = sliderPercent(KEY_TURN_PCT, KEY_TURN_SPEED)
        binding.turnSpeed.progress = turnSpeed
        binding.turnLabel.text = getString(R.string.turn_label, turnSpeed)
        binding.turnSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                binding.turnLabel.text = getString(R.string.turn_label, value)
                applyTurnFactor()
            }

            override fun onStartTrackingTouch(sb: SeekBar) = Unit
            override fun onStopTrackingTouch(sb: SeekBar) {
                prefs.edit().putInt(KEY_TURN_PCT, sb.progress).apply()
            }
        })

        // Sliderul merge de la 50 % la 150 %; valorile salvate din vechiul interval (100..400) se încadrează în el
        val steer = prefs.getInt(KEY_STEER_GAIN, STEER_DEFAULT_PCT).coerceIn(STEER_MIN_PCT, STEER_MAX_PCT)
        steerGain = steer / 100f
        lineSteer.steerScale = steerGain / Drivetrain.DEFAULT_STEER_GAIN
        binding.steer.progress = steer
        binding.steerLabel.text = getString(R.string.steer_label, steer)
        binding.steer.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, value: Int, fromUser: Boolean) {
                steerGain = value / 100f
                lineSteer.steerScale = steerGain / Drivetrain.DEFAULT_STEER_GAIN
                binding.steerLabel.text = getString(R.string.steer_label, value)
            }

            override fun onStartTrackingTouch(sb: SeekBar) = Unit
            override fun onStopTrackingTouch(sb: SeekBar) {
                prefs.edit().putInt(KEY_STEER_GAIN, sb.progress).apply()
            }
        })

        // Ce a învățat la urmărirea liniei rămâne între porniri; o apăsare lungă pe „Steer” o șterge
        lineSteer.learnedGain = prefs.getFloat(KEY_LEARN_GAIN, 1f)
        lineSteer.learnedSpeed = prefs.getFloat(KEY_LEARN_SPEED, 1f)
        binding.steerLabel.setOnLongClickListener {
            lineSteer.learnedGain = 1f
            lineSteer.learnedSpeed = 1f
            saveLearned()
            renderStatus()
            Toast.makeText(this, R.string.learned_reset, Toast.LENGTH_SHORT).show()
            true
        }

        // Fiecare tip de mașină își ține propriile inversări
        binding.chkInvA.setOnCheckedChangeListener { _, on ->
            invertA = on
            prefs.edit().putBoolean(invertKeyA(), on).apply()
        }
        binding.chkInvB.setOnCheckedChangeListener { _, on ->
            invertB = on
            prefs.edit().putBoolean(invertKeyB(), on).apply()
        }
        vehicleType = Drivetrain.VehicleType.entries.getOrElse(prefs.getInt(KEY_VEHICLE, 0)) {
            Drivetrain.VehicleType.DIFFERENTIAL
        }
        // Instalările vechi aveau deja tipul ales, deci un hub LEGO
        useCada = prefs.getString(KEY_CONTROLLER, CONTROLLER_LEGO) == CONTROLLER_CADA_TRACKED
        if (useCada) vehicleType = Drivetrain.VehicleType.DIFFERENTIAL
        applyVehicleType()
        // La fiecare pornire: întâi controllerul, apoi (doar pentru LEGO) tipul mașinii.
        // Rotirea ecranului nu recreează activitatea, deci nu reapare la rotire
        binding.controllerPicker.visibility = View.VISIBLE
        binding.cardControllerLego.setOnClickListener { selectController(cada = false) }
        binding.cardControllerCada.setOnClickListener { selectController(cada = true) }
        binding.cardType1.setOnClickListener {
            selectVehicle(Drivetrain.VehicleType.DIFFERENTIAL)
        }
        binding.cardType2.setOnClickListener {
            selectVehicle(Drivetrain.VehicleType.STEERING)
        }
        binding.btnVehicle.setOnClickListener {
            // Mașina stă pe loc cât timp se alege; motoarele ar primi altfel comenzi pentru alt montaj
            if (hub.isReady) stopAutonomous()
            binding.controllerPicker.visibility = View.VISIBLE
        }

        binding.btnConnect.setOnClickListener {
            if (hub.isReady) {
                autonomous.set(false)
                hub.disconnect()
            } else {
                onConnectClicked()
            }
        }
        binding.btnStart.setOnClickListener { startAutonomous() }
        binding.btnStop.setOnClickListener { stopAutonomous() }

        // Cât merge singur, orice atingere pe imagine îl oprește, la apăsare, nu la ridicarea degetului
        binding.overlay.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN && autonomous.get()) {
                stopAutonomous()
                v.performClick()
                true
            } else {
                false
            }
        }
        // Oprit, în modul urmărire: apăsare lungă pe imagine = alege din nou ținta
        binding.overlay.setOnLongClickListener {
            if (autonomous.get() || driveMode != DriveMode.FOLLOW) return@setOnLongClickListener false
            objectFollower.forgetTarget()
            Toast.makeText(this, R.string.target_reset, Toast.LENGTH_SHORT).show()
            true
        }

        driveMode = DriveMode.entries.getOrNull(prefs.getInt(KEY_DRIVE_MODE, 0))
            ?.takeIf { it in ENABLED_MODES } ?: ENABLED_MODES.first()
        setupRemote()
        updateModeButton()
        binding.btnMode.setOnClickListener {
            if (ENABLED_MODES.size < 2) return@setOnClickListener
            // Schimbarea modului în mers ar putea da o comandă bruscă; oprim întâi
            if (autonomous.get()) stopAutonomous()
            if (driveMode == DriveMode.REMOTE) stopRemote()
            driveMode = ENABLED_MODES[(ENABLED_MODES.indexOf(driveMode) + 1) % ENABLED_MODES.size]
            prefs.edit().putInt(KEY_DRIVE_MODE, driveMode.ordinal).apply()
            updateModeButton()
            renderStatus()
        }
    }

    private fun saveLearned() {
        prefs.edit()
            .putFloat(KEY_LEARN_GAIN, lineSteer.learnedGain)
            .putFloat(KEY_LEARN_SPEED, lineSteer.learnedSpeed)
            .apply()
    }

    /** LEGO: urmează alegerea tipului de mașină. CaDA C8300x: e mereu șenilata. */
    private fun selectController(cada: Boolean) {
        // Alt controller decât cel conectat: îl închidem pe cel vechi
        if (cada != useCada && hub.state != MotorHub.State.IDLE) {
            autonomous.set(false)
            hub.disconnect()
            attachedPorts.clear()
            hubText = "Hub: disconnected"
        }
        useCada = cada
        prefs.edit().putString(KEY_CONTROLLER, if (cada) CONTROLLER_CADA_TRACKED else CONTROLLER_LEGO).apply()
        binding.controllerPicker.visibility = View.GONE
        if (cada) {
            // Fără a doua întrebare: CaDA C8300x e mereu șenilata
            selectVehicle(Drivetrain.VehicleType.DIFFERENTIAL)
            return
        }
        showVehicleChoices()
        binding.vehiclePicker.visibility = View.VISIBLE
        updateButtons()
        renderStatus()
    }

    /** Doar pentru LEGO: tipul 1 sau tipul 2 cu direcție. */
    private fun showVehicleChoices() {
        binding.cardType1Desc.setText(R.string.vehicle_type1_desc)
        binding.cardType2Title.setText(R.string.vehicle_type2)
        binding.cardType2Desc.setText(R.string.vehicle_type2_desc)
        binding.cardType2Image.setImageResource(R.drawable.vehicle_type2)
    }

    private fun selectVehicle(type: Drivetrain.VehicleType) {
        vehicleType = type
        prefs.edit().putInt(KEY_VEHICLE, type.ordinal).apply()
        binding.vehiclePicker.visibility = View.GONE
        applyVehicleType()
        // Conectat deja: direcția se calibrează acum, fără reconectare
        if (hub.isReady && type == Drivetrain.VehicleType.STEERING) startCalibration()
        updateButtons()
        renderStatus()
    }

    private fun applyVehicleType() {
        val steering = vehicleType == Drivetrain.VehicleType.STEERING
        // La tipul 1 cu LEGO motoarele sunt montate în oglindă: implicit A (stânga) e inversat.
        // Hubul CaDA are motoarele în el, deja în sensul de mers
        invertA = prefs.getBoolean(invertKeyA(), !steering && !useCada)
        invertB = prefs.getBoolean(invertKeyB(), false)
        binding.chkInvA.isChecked = invertA
        binding.chkInvB.isChecked = invertB
        binding.chkInvA.setText(if (steering) R.string.invert_a_steer else R.string.invert_a)
        binding.chkInvB.setText(if (steering) R.string.invert_b_drive else R.string.invert_b)
        binding.btnVehicle.setText(
            when {
                useCada -> R.string.vehicle_btn_cada
                steering -> R.string.vehicle_btn_2
                else -> R.string.vehicle_btn_1
            }
        )
        binding.steerGroup.visibility = if (steering) View.VISIBLE else View.GONE
        binding.turnGroup.visibility = if (steering) View.GONE else View.VISIBLE
        lineFollower.stopWhenLost = tracks
        // Pe CaDA cu roți, regulatorul pe poziția liniei: vederea de sus nu e calibrată pentru camera de pe el
        lineFollower.usePursuit = !useCada
        applyTurnFactor()
        steeringRange = null
        steerText = ""
        updateRemotePanel()
    }

    /** Sliderele arată 0..100 %: 0 % e cel mai încet, 100 % cel mai repede. Intern, factor 0,4 .. 2. */
    private fun sliderFactor(percent: Int) = SLIDER_MIN_FACTOR + (SLIDER_MAX_FACTOR - SLIDER_MIN_FACTOR) * percent / 100f

    /**
     * Tipul 2 la urmărirea liniei: 100 % pe slider înseamnă motorul de tracțiune la maxim pe drum drept
     * (BASE_SPEED · factor = 100). 0 % rămâne la fel de încet ca la celelalte moduri.
     */
    private fun lineSteerFactor(percent: Int): Float {
        val max = 100f / LineSteerController.BASE_SPEED
        return SLIDER_MIN_FACTOR + (max - SLIDER_MIN_FACTOR) * percent / 100f
    }

    /** Valoarea salvată; cea veche (40..200 %) se convertește, ca mașina să meargă la fel. */
    private fun sliderPercent(key: String, oldKey: String): Int {
        if (prefs.contains(key)) return prefs.getInt(key, 0)
        val old = prefs.getInt(oldKey, 100) / 100f
        return ((old - SLIDER_MIN_FACTOR) / (SLIDER_MAX_FACTOR - SLIDER_MIN_FACTOR) * 100f).roundToInt().coerceIn(0, 100)
    }

    /** Tipul 1 are slider propriu; la tipul 2 raportul viraj/viteză dă unghiul, deci rămân egale. */
    private fun applyTurnFactor() {
        val steering = vehicleType == Drivetrain.VehicleType.STEERING
        val factor = sliderFactor(if (steering) binding.speed.progress else binding.turnSpeed.progress)
        turnFactor = factor
        avoider.turnFactor = factor
        lineFollower.turnFactor = factor
        objectFollower.turnFactor = factor
    }

    private fun invertKeyA() = when {
        vehicleType == Drivetrain.VehicleType.STEERING -> KEY_INV_STEER
        useCada -> KEY_INV_CADA_A
        else -> KEY_INV_A
    }

    private fun invertKeyB() = when {
        vehicleType == Drivetrain.VehicleType.STEERING -> KEY_INV_DRIVE
        useCada -> KEY_INV_CADA_B
        else -> KEY_INV_B
    }

    private fun updateModeButton() {
        binding.btnMode.setText(
            when (driveMode) {
                DriveMode.AVOID -> R.string.mode_obstacles
                DriveMode.LINE -> R.string.mode_line
                DriveMode.FOLLOW -> R.string.mode_follow
                DriveMode.REMOTE -> R.string.mode_remote
            }
        )
        updateRemotePanel()
        // Pragul de podea nu e folosit la urmărirea liniei; pe ecran rămân doar reglajele care au efect
        binding.thresholdGroup.visibility =
            if (driveMode == DriveMode.LINE || driveMode == DriveMode.REMOTE) View.GONE else View.VISIBLE
    }

    private fun updateButtons() {
        val ready = hub.isReady
        val busy = finder.isScanning ||
            hub.state == MotorHub.State.SCANNING || hub.state == MotorHub.State.CONNECTING
        binding.btnConnect.isEnabled = !busy
        binding.btnConnect.setText(
            when {
                ready -> R.string.btn_disconnect
                busy -> R.string.btn_connecting
                else -> R.string.btn_connect
            }
        )
        val steeringReady = vehicleType == Drivetrain.VehicleType.DIFFERENTIAL || steeringRange != null
        binding.btnStart.isEnabled = ready && steeringReady && !autonomous.get()
        binding.btnStop.isEnabled = ready
    }

    private fun renderStatus() {
        val f = lastFree
        val ports = (if (attachedPorts.isEmpty()) "" else " | motors " + attachedPorts.joinToString(" ") { LegoHubController.portName(it) }) +
            (if (steerText.isEmpty()) "" else " | $steerText")
        if (driveMode == DriveMode.REMOTE) {
            val l = binding.remoteLeft.value
            val r = binding.remoteRight.value
            val what = if (vehicleType == Drivetrain.VehicleType.STEERING) {
                String.format(Locale.US, "drive %+d  steer %+d", l, r)
            } else {
                String.format(Locale.US, "A %+d  B %+d", l, r)
            }
            binding.status.text = String.format(Locale.US, "%s%s\nREMOTE | %s", hubText, ports, what)
            return
        }
        if (driveMode == DriveMode.LINE) {
            val steering = vehicleType == Drivetrain.VehicleType.STEERING
            val auto = when {
                steering -> "${lineSteer.mode}"
                tracks -> "${trackRecovery.phase} ${trackMixer.motion}"
                else -> "${lineFollower.mode}"
            }
            // La tipul 2 arătăm și ce a învățat: cât din viraj și cât din viteză folosește
            val learned = if (steering) {
                String.format(Locale.US, " | learned steer %.0f%% speed %.0f%%", lineSteer.learnedGain * 100, lineSteer.learnedSpeed * 100)
            } else {
                ""
            }
            val mode = (if (autonomous.get()) "AUTO $auto" else "manual") + learned
            val pos = lastLinePos
            val line = if (pos.isNaN()) "no line" else String.format(Locale.US, "line at %+.2f", pos)
            binding.status.text = String.format(Locale.US, "%s%s\n%s | %s", hubText, ports, line, mode)
            return
        }
        if (driveMode == DriveMode.FOLLOW) {
            val mode = if (autonomous.get()) "AUTO ${objectFollower.mode}" else "manual"
            val target = if (lastTargetFound) {
                String.format(
                    Locale.US, "%s at %+.2f, distance %.2f",
                    if (objectFollower.locked) "locked target" else "nearest object",
                    objectFollower.bearing, objectFollower.distance
                )
            } else {
                "no target"
            }
            binding.status.text = String.format(Locale.US, "%s%s\n%s | %s", hubText, ports, target, mode)
            return
        }
        val mode = if (autonomous.get()) "AUTO ${avoider.mode}" else "manual"
        val ref = lastRef
        binding.status.text = String.format(
            Locale.US, "%s%s\nfree L %.2f  C %.2f  R %.2f | %s\nfloor Y %.0f U %.0f V %.0f",
            hubText, ports, f[0], f[1], f[2], mode, ref[0], ref[1], ref[2]
        )
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ---------------- Mod autonom ----------------

    private fun startAutonomous() {
        if (!hub.isReady) return
        if (vehicleType == Drivetrain.VehicleType.STEERING && steeringRange == null) return
        avoider.reset()
        lineFollower.reset()
        lineSteer.reset()
        lineDetector.reset()
        objectFollower.reset()
        trackMixer.resetAll()
        trackRecovery.reset()
        missingFrames = 0
        lastGoodLinePos = Float.NaN
        hub.arm()
        autonomous.set(true)
        hub.setLed(MotorHub.Led.BLUE)
        updateButtons()
        renderStatus()
    }

    private fun stopAutonomous() {
        // Mai întâi oprim bucla, apoi frâna golește coada BLE
        autonomous.set(false)
        hub.emergencyBrake()
        // STOP oprește și calibrarea; se poate relua din dialogul care apare
        calibrator.cancel()
        saveLearned()
        if (hub.isReady) hub.setLed(MotorHub.Led.GREEN)
        updateButtons()
        renderStatus()
    }

    // ---------------- Telecomandă ----------------

    // Hubul a primit arm() pentru telecomandă (emergencyBrake și deconectarea îl dezarmează)
    @Volatile private var remoteArmed = false

    private fun setupRemote() {
        val changed: (Int) -> Unit = {
            // Comanda pleacă imediat, nu abia la următorul tic
            sendRemote()
            renderStatus()
        }
        binding.remoteLeft.onValueChanged = changed
        binding.remoteRight.onValueChanged = changed
    }

    /**
     * Șenilată și tipul 1: două slidere verticale, câte unul pe motor (A stânga, B dreapta), ca la o
     * telecomandă de șenilată. Tipul 2: vertical pentru mers (B), orizontal pentru direcție (A).
     */
    private fun updateRemotePanel() {
        val remote = driveMode == DriveMode.REMOTE
        // Telecomanda se ține culcat, cu un deget mare pe fiecare slider; celelalte moduri se rotesc liber
        val wantedOrientation = if (remote) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        if (requestedOrientation != wantedOrientation) requestedOrientation = wantedOrientation
        binding.remotePanel.visibility = if (remote) View.VISIBLE else View.GONE
        binding.btnStart.visibility = if (remote) View.GONE else View.VISIBLE
        binding.btnStop.visibility = if (remote) View.GONE else View.VISIBLE
        // Speed și Turn nu se aplică: sliderele telecomenzii trimit puterea direct; sliderele primesc toată înălțimea
        binding.bottomBar.visibility = if (remote) View.GONE else View.VISIBLE
        val steering = vehicleType == Drivetrain.VehicleType.STEERING
        binding.remoteLeft.label = getString(
            when {
                steering -> R.string.remote_drive
                tracks -> R.string.remote_left_track
                else -> R.string.remote_left_wheel
            }
        )
        binding.remoteRight.label = getString(
            when {
                steering -> R.string.remote_steer
                tracks -> R.string.remote_right_track
                else -> R.string.remote_right_wheel
            }
        )
        binding.remoteRight.vertical = !steering
        // Sliderele stau lipite de marginea din stânga și din dreapta a ecranului, ca la o telecomandă ținută
        // cu degetele mari; sub butoanele de sus (START și STOP nu se văd în telecomandă)
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val side = dp(12)
        val top = dp(if (portrait) 200 else 124)
        binding.remoteLeft.layoutParams = (binding.remoteLeft.layoutParams as FrameLayout.LayoutParams).apply {
            marginStart = side
            topMargin = top
            bottomMargin = dp(12)
        }
        binding.remoteRight.layoutParams = (binding.remoteRight.layoutParams as FrameLayout.LayoutParams).apply {
            marginEnd = side
            topMargin = top
            // Aceeași înălțime ca sliderul de mers: bara stânga-dreapta e la jumătate, la nivelul lui zero
            height = FrameLayout.LayoutParams.MATCH_PARENT
            gravity = Gravity.END
            bottomMargin = dp(12)
            if (steering) {
                width = dp(if (portrait) 220 else 300)
            } else {
                width = dp(110)
            }
        }
        binding.remoteHint.setText(
            if (steering && steeringRange == null) R.string.remote_hint_uncalibrated else R.string.remote_hint
        )
        uiHandler.removeCallbacks(remoteTick)
        if (remote) uiHandler.post(remoteTick) else stopRemote()
        // Camera doar în modurile care se uită la podea
        binding.overlay.visibility = if (remote) View.GONE else View.VISIBLE
        binding.overlay.clear()
        binding.preview.visibility = if (remote) View.INVISIBLE else View.VISIBLE
        if (remote) stopCamera()
        else if (cameraStoppedForRemote && hasPermission(Manifest.permission.CAMERA)) {
            cameraStoppedForRemote = false
            startCamera()
        }
        renderStatus()
    }

    private val remoteTick = object : Runnable {
        override fun run() {
            if (driveMode != DriveMode.REMOTE) return
            sendRemote()
            uiHandler.postDelayed(this, REMOTE_TICK_MS)
        }
    }

    /** Valorile sliderelor merg direct la motoare, cu inversările alese, fără impulsuri sau regulator. */
    private fun sendRemote() {
        if (driveMode != DriveMode.REMOTE || !hub.isReady) return
        val l = binding.remoteLeft.value
        val r = binding.remoteRight.value
        if (!remoteArmed) {
            // Nimic de trimis cât timp sliderele stau la zero și hubul nu a fost încă armat
            if (l == 0 && r == 0) return
            hub.arm()
            remoteArmed = true
        }
        if (vehicleType == Drivetrain.VehicleType.STEERING) {
            val range = steeringRange
            val drive = if (invertB) -l else l
            if (range == null) {
                // Direcția nu e calibrată: merge doar tracțiunea
                hub.setMotors(speedA = 0, speedB = drive)
            } else {
                val p = Drivetrain.steerPorts(Drivetrain.SteerDrive(r / 100f, l), range, invertA, invertB)
                legoHub.setSteerAndDrive(steerPosition = p.steerPosition, speedB = p.speedB)
            }
        } else {
            hub.setMotors(speedA = if (invertA) -l else l, speedB = if (invertB) -r else r)
        }
    }

    /** Ieșirea din telecomandă: sliderele la zero, frână. */
    private fun stopRemote() {
        uiHandler.removeCallbacks(remoteTick)
        binding.remoteLeft.release()
        binding.remoteRight.release()
        if (remoteArmed) {
            remoteArmed = false
            hub.emergencyBrake()
        }
    }

    /** Rulează pe thread-ul de analiză, la fiecare cadru. */
    private fun onFrame(r: FloorResult) {
        binding.overlay.update(r)
        lastFree = r.free
        lastRef = floatArrayOf(r.refY, r.refU, r.refV)

        // Ținta se calculează și în manual, ca statusul să arate ce ar urmări
        val following = driveMode == DriveMode.FOLLOW
        val now = SystemClock.uptimeMillis()
        val followDrive = if (following) objectFollower.decide(r, now) else null
        if (following) lastTargetFound = objectFollower.mode != ObjectFollower.Mode.NO_TARGET
        binding.overlay.target = if (following) objectFollower.tracked else null

        if (autonomous.get()) {
            if (followDrive != null && vehicleType == Drivetrain.VehicleType.STEERING) {
                // Tipul 2 are regula lui de urmărire: roțile spre țintă, fără „rotire pe loc” inversată
                sendSteer(objectFollower.steering(followDrive, steerGain / Drivetrain.DEFAULT_STEER_GAIN))
            } else {
                sendDrive(followDrive ?: avoider.decide(r.free, now, r.frontDistance))
            }
        }

        throttledStatus()
    }

    /** Ca onFrame, dar pentru modul linie. */
    // Diagnostic: cadrele în care poziția liniei sare brusc se salvează pe telefon (cel mult JUMP_PAIRS perechi),
    // în Android/data/ro.awebdesign.brickpilot/files/jumps
    private var jumpPairs = 0

    // Diagnostic: cât timp merge singur, un cadru la RUN_CAPTURE_MS (cel mult RUN_CAPTURES), în files/run
    private var runCaptures = 0
    private var lastRunCaptureMs = 0L

    private fun captureRun() {
        if (!autonomous.get() || runCaptures >= RUN_CAPTURES) return
        val now = SystemClock.uptimeMillis()
        if (now - lastRunCaptureMs < RUN_CAPTURE_MS) return
        lastRunCaptureMs = now
        val dir = getExternalFilesDir("run") ?: return
        runCaptures++
        lineDetector.saveRecent(dir, String.format(Locale.US, "%d", now))
        Log.i(TAG, "Cadru salvat $now: ${trackMixer.motion}, linia la %.2f".format(lastLinePos))
    }

    // Câte cadre la rând nu s-a văzut linia, și unde era ultima dată
    private var missingFrames = 0
    private var lastGoodLinePos = Float.NaN
    private var lossCaptures = 0

    /** Diagnostic: cadrele din clipa în care dispare linia, ca să se vadă ce o face să dispară. */
    private fun captureLoss() {
        if (lossCaptures >= JUMP_PAIRS || lastGoodLinePos.isNaN()) return
        val dir = getExternalFilesDir("lost") ?: return
        lossCaptures++
        val tag = String.format(Locale.US, "%d_after_%+.2f", SystemClock.uptimeMillis(), lastGoodLinePos)
        lineDetector.saveRecent(dir, tag)
        Log.i(TAG, "Linie pierdută ($tag): ${lineDetector.lastRejects}")
    }

    private fun captureJump(pos: Float) {
        val before = lastLinePos
        if (jumpPairs >= JUMP_PAIRS || pos.isNaN() || before.isNaN() || abs(pos - before) < JUMP_LIMIT) return
        val dir = getExternalFilesDir("jumps") ?: return
        jumpPairs++
        val tag = String.format(Locale.US, "%d_%+.2f_%+.2f", SystemClock.uptimeMillis(), before, pos)
        lineDetector.saveRecent(dir, tag)
        Log.i(TAG, "Salt al liniei $before -> $pos, cadre salvate: $tag")
    }

    private fun onLineFrame(r: LineResult) {
        binding.overlay.updateLine(r)
        // Punctul țintit, ca să se vadă unde vrea să ajungă mașina
        val p = if (vehicleType == Drivetrain.VehicleType.STEERING) lineSteer.pursuit else lineFollower.pursuit
        binding.overlay.aim = if (autonomous.get() && !p.aimX.isNaN()) floatArrayOf(p.aimX, p.aimY) else null
        val pos = LineFollower.position(r)
        captureJump(pos)
        captureRun()
        lastLinePos = LineFollower.position(r)

        if (autonomous.get()) {
            val now = SystemClock.uptimeMillis()
            if (vehicleType == Drivetrain.VehicleType.STEERING) {
                sendSteer(lineSteer.decide(r, now))
            } else if (tracks) {
                sendTrackLine(r, now)
            } else {
                sendDrive(lineFollower.decide(r, now))
            }
        }

        throttledStatus()
    }

    /**
     * Șenilata, modul linie: cu banda văzută o urmărește și își notează pașii; fără ea se oprește, reface
     * pașii înapoi (fiecare inversat: înainte-dreapta-înainte devine înapoi-stânga-înapoi), apoi caută.
     */
    private fun sendTrackLine(r: LineResult, now: Long) {
        // Doar ca să știe unde a fost linia ultima dată (lastSide), pentru căutare
        lineFollower.decide(r, now)
        // Un cadru sau două fără linie (mișcat la pornire) nu înseamnă linie pierdută: pe telefon, fiecare astfel
        // de clipă oprea robotul 0,4 s și îl dădea înapoi, așa că stătea aproape tot timpul pe loc. Linia
        // contează pierdută doar după LOST_FRAMES cadre la rând; până atunci merge cu ultima poziție bună
        val nearPos = LineFollower.position(r, TrackMixer.LINE_LOOKAHEAD)
        if (r.found) {
            missingFrames = 0
            lastGoodLinePos = nearPos
        } else {
            if (missingFrames == 0) captureLoss()
            missingFrames++
        }
        val lost = !r.found && missingFrames >= LOST_FRAMES
        val coasting = !r.found && !lost && !lastGoodLinePos.isNaN()
        val before = trackRecovery.phase
        val recover = if (coasting) null else trackRecovery.next(r.found, now, trackSearch, lineFollower.lastSide)
        if (trackRecovery.phase != before) {
            Log.i(TAG, "Linie: $before -> ${trackRecovery.phase} (pași: ${trackRecovery.stepCount})")
        }
        if (recover != null) {
            trackMixer.reset()
            sendTracks(recover.a.roundToInt(), recover.b.roundToInt())
            return
        }
        val motionBefore = trackMixer.motion
        val linePos = if (coasting) lastGoodLinePos else nearPos
        val p = trackMixer.mixLine(
            linePos, speedFactor, turnFactor, invertA = false, invertB = false, nowMs = now,
            yawDeg = yawSensor.yawDeg, yawRateDegS = yawSensor.rateDegS
        )
        if (trackMixer.motion != motionBefore) {
            Log.d(TAG, "Mișcare: ${trackMixer.motion} (linia la %.2f, benzi %s, pas %.0f°, putere %d, giroscop %.0f°, anticipare %.2f s, depășire %.0f°)".format(linePos, r.positions.joinToString(" ") { if (it.isNaN()) "--" else "%.2f".format(it) }, trackMixer.gyroStepDeg, trackMixer.gyroPower, yawSensor.yawDeg, trackMixer.gyroLeadS, trackMixer.lastOvershootDeg))
        }
        trackRecovery.record(now, Move(p.a.toFloat(), p.b.toFloat()))
        sendTracks(p.a, p.b)
    }

    /** Vitezele logice ale șenilelor (stânga, dreapta) la porturi, cu inversările alese. */
    private fun sendTracks(left: Int, right: Int) =
        hub.setMotors(speedA = if (invertA) -left else left, speedB = if (invertB) -right else right)

    // Căutarea șenilatei: rotire pe loc cu puterea din sliderul Turn (dar cel puțin cea care mișcă șenilele),
    // mers drept cu puterea minimă; LineRecovery le dă în impulsuri scurte
    private val trackSearch = object : LineRecovery.SearchMoves {
        override fun turn(side: Int): Move {
            // Puterea care chiar rotește robotul pe loc (învățată cu giroscopul); 14 nu-l mișca deloc
            val p = maxOf(trackMixer.gyroPower, TrackMixer.turnPulse(turnFactor).power).toFloat()
            return Move(side * p, -side * p)
        }

        override fun forward() = Move(TrackMixer.FORWARD_MIN.toFloat(), TrackMixer.FORWARD_MIN.toFloat())
        override fun back() = Move(-TrackMixer.FORWARD_MIN.toFloat(), -TrackMixer.FORWARD_MIN.toFloat())
    }

    /** Tipul 2, modul linie: unghiul și viteza vin direct din LineSteerController. */
    private fun sendSteer(s: Drivetrain.SteerDrive) {
        val range = steeringRange ?: return
        val p = Drivetrain.steerPorts(s, range, invertA, invertB)
        legoHub.setSteerAndDrive(steerPosition = p.steerPosition, speedB = p.speedB)
    }

    // Doar pentru jurnal: ultima comandă de mers scrisă în logcat
    private var lastLoggedDrive: Drive? = null

    private fun sendDrive(d: Drive) {
        if (vehicleType == Drivetrain.VehicleType.STEERING) {
            val range = steeringRange ?: return
            val p = Drivetrain.toSteerPorts(d, range, invertA, invertB, steerGain)
            legoHub.setSteerAndDrive(steerPosition = p.steerPosition, speedB = p.speedB)
        } else {
            // Șenilata CaDA virează rotindu-se pe loc, cu șenilele în sensuri opuse
            val p = if (tracks) {
                trackMixer.mix(d, speedFactor, turnFactor, invertA, invertB, SystemClock.uptimeMillis())
            } else {
                Drivetrain.toPorts(d, invertA, invertB)
            }
            if (useCada && d != lastLoggedDrive) {
                lastLoggedDrive = d
                Log.d(TAG, "Drive $d (inv A $invertA, inv B $invertB) -> stânga ${p.a}, dreapta ${p.b}")
            }
            hub.setMotors(speedA = p.a, speedB = p.b)
        }
    }

    private fun throttledStatus() {
        val now = SystemClock.uptimeMillis()
        if (now - lastStatusMs > STATUS_INTERVAL_MS) {
            lastStatusMs = now
            runOnUiThread { renderStatus() }
        }
    }

    // ---------------- Hub ----------------

    private fun onConnectClicked() {
        if (!hasBluetoothPermissions()) {
            requestPermissionsIfNeeded()
            return
        }
        if (!hub.isBluetoothEnabled) {
            enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        showPairingDialog()
    }

    private fun showPairingDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.pairing_title)
            .setMessage(if (useCada) R.string.pairing_msg_cada else R.string.pairing_msg)
            .setPositiveButton(R.string.pairing_go) { _, _ -> findHub() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Caută hubul controllerului ales: LEGO după serviciu, CaDA după nume. */
    private fun findHub() {
        hubText = "Hub: searching..."
        finder.start(hub.type, listener = this)
        updateButtons()
        renderStatus()
    }

    override fun onHubFound(device: BluetoothDevice, type: HubType, name: String) {
        Log.i(TAG, "Hub found: $name (${type.displayName})")
        hubText = "Hub: found $name"
        hub.connectTo(device)
        updateButtons()
        renderStatus()
    }

    override fun onFindFailed(message: String) {
        hubText = "Hub: $message"
        updateButtons()
        renderStatus()
    }

    override fun onStateChanged(state: MotorHub.State, message: String) {
        hubText = "Hub: $message"
        Log.i(TAG, "Hub $state, car type $vehicleType")
        if (state != MotorHub.State.READY) {
            autonomous.set(false)
            remoteArmed = false
            stopCalibration()
            if (state == MotorHub.State.DISCONNECTED) {
                attachedPorts.clear()
            }
        } else if (vehicleType == Drivetrain.VehicleType.STEERING) {
            startCalibration()
        }
        updateButtons()
        renderStatus()
    }

    // ---------------- Calibrarea direcției (tipul 2) ----------------

    private fun startCalibration() {
        steeringRange = null
        steerText = "steering: calibrating..."
        Log.i(TAG, "Steering calibration started")
        legoHub.subscribeFine(LegoHubController.PORT_A)
        calibrator.start(SystemClock.uptimeMillis())
        uiHandler.removeCallbacks(calibrationTick)
        uiHandler.postDelayed(calibrationTick, CALIBRATION_TICK_MS)
        updateButtons()
        renderStatus()
    }

    /** La deconectare: nu mai avem ce calibra și nici calibrare valabilă. */
    private fun stopCalibration() {
        uiHandler.removeCallbacks(calibrationTick)
        steeringRange = null
        steerText = ""
    }

    private val calibrationTick = object : Runnable {
        override fun run() {
            calibrator.tick(SystemClock.uptimeMillis())
            if (calibrator.isRunning) uiHandler.postDelayed(this, CALIBRATION_TICK_MS)
        }
    }

    private inner class CalibrationOutput : SteeringCalibrator.Output {
        override fun runSteer(speed: Int, maxPower: Int) = legoHub.runLimited(LegoHubController.PORT_A, speed, maxPower)
        override fun brakeSteer() = legoHub.brakePort(LegoHubController.PORT_A)
        override fun requestSteerPosition() = legoHub.requestPosition(LegoHubController.PORT_A)
        override fun onEndFound(position: Int) { Log.i(TAG, "Steering end at $position°") }
        override fun centerSteer(position: Int) = legoHub.moveTo(LegoHubController.PORT_A, position)

        override fun onCalibrated(range: SteeringRange) {
            steeringRange = range
            updateRemotePanel()
            steerText = "steering ±${range.half}°"
            Log.i(TAG, "Steering calibrated: center ${range.center}, ±${range.half}°")
            updateButtons()
            renderStatus()
        }

        override fun onFailed(message: String) {
            Log.w(TAG, "Steering calibration failed: $message")
            uiHandler.removeCallbacks(calibrationTick)
            steerText = "steering not calibrated"
            updateButtons()
            renderStatus()
            if (!hub.isReady || isFinishing) return
            AlertDialog.Builder(this@MainActivity)
                .setTitle(R.string.calib_failed_title)
                .setMessage(message)
                .setPositiveButton(R.string.calib_retry) { _, _ -> if (hub.isReady) startCalibration() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    /** Fiecare hub are listenerul lui; evenimentele hubului nefolosit acum se ignoră. */
    private inner class HubEvents(private val cada: Boolean) : MotorHub.Listener {
        override fun onStateChanged(state: MotorHub.State, message: String) {
            if (cada == useCada) this@MainActivity.onStateChanged(state, message)
        }

        override fun onPortAttached(port: Int, typeId: Int, attached: Boolean) {
            if (cada == useCada) this@MainActivity.onPortAttached(port, typeId, attached)
        }

        override fun onEncoder(port: Int, degrees: Int) {
            if (cada == useCada) this@MainActivity.onEncoder(port, degrees)
        }
    }

    override fun onPortAttached(port: Int, typeId: Int, attached: Boolean) {
        if (port > LegoHubController.PORT_D) return
        if (attached) attachedPorts.add(port) else attachedPorts.remove(port)
        renderStatus()
    }

    // Doar calibrarea direcției folosește encoderul, iar acolo doar motorul A
    override fun onEncoder(port: Int, degrees: Int) {
        if (port == LegoHubController.PORT_A && calibrator.isRunning) calibrator.onPosition(degrees, SystemClock.uptimeMillis())
    }

    // ---------------- Cameră ----------------

    // Dacă aplicația pornește cu ecranul blocat în portret, analiza ar primi cadre rotite greșit
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) = updateRotation()
    }

    private fun updateRotation() {
        val rotation = binding.root.display?.rotation ?: return
        previewUseCase?.targetRotation = rotation
        analysisUseCase?.targetRotation = rotation
    }

    /** Telecomanda nu are nevoie de cameră: o închidem de tot (fără imagine și fără analiză). */
    private fun stopCamera() {
        cameraStoppedForRemote = true
        if (!cameraStarted) return
        cameraStarted = false
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            future.get().unbindAll()
            previewUseCase = null
            analysisUseCase = null
        }, ContextCompat.getMainExecutor(this))
    }

    private fun startCamera() {
        cameraStarted = true
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()

            // Același raport 4:3 la preview și analiză, ca grila să se suprapună corect
            val previewSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .build()
            val preview = Preview.Builder()
                .setResolutionSelector(previewSelector)
                .build()
            binding.preview.scaleType = PreviewView.ScaleType.FIT_CENTER
            preview.setSurfaceProvider(binding.preview.surfaceProvider)

            val analysisSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(
                    ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                )
                .build()
            val analysisBuilder = ImageAnalysis.Builder()
                .setResolutionSelector(analysisSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            fixFrameRate(analysisBuilder)
            val analysis = analysisBuilder.build()
            // Fiecare cadru merge la viziunea modului curent
            analysis.setAnalyzer(cameraExecutor) { image ->
                val ageNs = SystemClock.elapsedRealtimeNanos() - image.imageInfo.timestamp
                val start = SystemClock.uptimeMillis()
                when (driveMode) {
                    DriveMode.LINE -> lineDetector.analyze(image)
                    // Cadrele care mai vin până se închide camera nu se analizează: altfel grila detectorului de
                    // podea rămânea pe ecran și apărea la întoarcerea în modul linie
                    DriveMode.REMOTE -> image.close()
                    else -> analyzer.analyze(image)
                }
                frameStats(ageNs / 1_000_000, SystemClock.uptimeMillis() - start)
            }
            previewUseCase = preview
            analysisUseCase = analysis
            updateRotation()

            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) {
                Log.e(TAG, "Nu pot porni camera", e)
                cameraStarted = false
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // În lumină slabă camera coboară singură la 15 cadre/s sau mai puțin, adică o reacție de două ori mai lentă
    @OptIn(ExperimentalCamera2Interop::class)
    private fun fixFrameRate(builder: ImageAnalysis.Builder) {
        Camera2Interop.Extender(builder)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
    }

    // Statistici în logcat: cadre pe secundă, vechimea cadrului la analiză și durata analizei
    private var statFrames = 0
    private var statAgeMs = 0L
    private var statWorkMs = 0L
    private var statStartMs = 0L

    private fun frameStats(ageMs: Long, workMs: Long) {
        val now = SystemClock.uptimeMillis()
        if (statStartMs == 0L) statStartMs = now
        statFrames++
        statAgeMs += ageMs
        statWorkMs += workMs
        if (now - statStartMs >= 3000) {
            Log.d(
                TAG, "Cameră: %.1f cadre/s, cadru vechi de %d ms, analiză %d ms".format(
                    Locale.US, statFrames * 1000f / (now - statStartMs), statAgeMs / statFrames, statWorkMs / statFrames
                )
            )
            statFrames = 0
            statAgeMs = 0
            statWorkMs = 0
            statStartMs = now
        }
    }

    // ---------------- Permisiuni ----------------

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.CAMERA, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun hasPermission(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun hasBluetoothPermissions() =
        requiredPermissions().filter { it != Manifest.permission.CAMERA }.all(::hasPermission)

    private fun requestPermissionsIfNeeded() {
        val missing = requiredPermissions().filterNot(::hasPermission)
        if (missing.isEmpty()) onPermissionsResult() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun onPermissionsResult() {
        if (hasPermission(Manifest.permission.CAMERA)) {
            if (!cameraStarted && driveMode != DriveMode.REMOTE) startCamera()
        } else {
            showPermissionDialog(R.string.perm_camera_msg)
            return
        }
        if (!hasBluetoothPermissions()) {
            hubText = getString(R.string.perm_bt_msg)
            renderStatus()
            showPermissionDialog(R.string.perm_bt_msg)
        }
    }

    private fun showPermissionDialog(messageRes: Int) {
        AlertDialog.Builder(this)
            .setTitle(R.string.perm_title)
            .setMessage(messageRes)
            .setCancelable(false)
            .setPositiveButton(R.string.perm_retry) { _, _ ->
                permissionLauncher.launch(requiredPermissions().filterNot(::hasPermission).toTypedArray())
            }
            .setNeutralButton(R.string.perm_settings) { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
            .setNegativeButton(R.string.perm_exit) { _, _ ->
                if (!hasPermission(Manifest.permission.CAMERA)) finish()
            }
            .show()
    }

    companion object {
        private const val TAG = "BrickPilot"
        private const val PREFS = "brickpilot"
        private const val KEY_THRESHOLD = "threshold"
        private const val KEY_SPEED = "speed"
        private const val KEY_TURN_SPEED = "turn_speed"
        private const val KEY_SPEED_PCT = "speed_pct"
        private const val KEY_TURN_PCT = "turn_pct"
        private const val SLIDER_MIN_FACTOR = 0.4f
        private const val SLIDER_MAX_FACTOR = 2f
        private const val STEER_MIN_PCT = 50
        private const val STEER_MAX_PCT = 150
        private const val STEER_DEFAULT_PCT = 100
        private const val KEY_DRIVE_MODE = "drive_mode"

        // Temporar doar modul linie; ocolirea și urmărirea obstacolelor revin când adăugăm aici
        // DriveMode.AVOID și DriveMode.FOLLOW
        private val ENABLED_MODES = listOf(DriveMode.LINE, DriveMode.REMOTE)

        // Telecomanda retrimite comanda des, ca paza hubului (400 ms fără comandă = frână) să nu oprească motoarele
        private const val REMOTE_TICK_MS = 100L
        private const val JUMP_LIMIT = 0.3f
        private const val JUMP_PAIRS = 15
        // Linia contează pierdută doar după atâtea cadre la rând fără ea (~0,2 s)
        private const val LOST_FRAMES = 6
        private const val RUN_CAPTURE_MS = 500L
        private const val RUN_CAPTURES = 80
        // Chei noi: setările vechi presupuneau A = dreapta și nu mai sunt valabile
        private const val KEY_INV_A = "inv_a_left"
        private const val KEY_INV_B = "inv_b_right"
        private const val KEY_INV_STEER = "inv_a_steer"
        private const val KEY_INV_DRIVE = "inv_b_drive"
        private const val KEY_VEHICLE = "vehicle_type"
        private const val KEY_CONTROLLER = "controller"
        private const val CONTROLLER_LEGO = "lego"
        private const val CONTROLLER_CADA_TRACKED = "cada_c8300x"
        private const val KEY_INV_CADA_A = "inv_cada_left"
        private const val KEY_INV_CADA_B = "inv_cada_right"
        private const val KEY_STEER_GAIN = "steer_gain"
        private const val KEY_LEARN_GAIN = "learn_gain_v2"
        private const val KEY_LEARN_SPEED = "learn_speed_v2"
        private const val STATUS_INTERVAL_MS = 150L
        private const val CALIBRATION_TICK_MS = 50L
        // Pe verticală START și STOP sunt mai joase, ca să nu acopere chenarul galben al podelei
        private const val BOTTOM_BUTTON_PORTRAIT = 96
    }
}
