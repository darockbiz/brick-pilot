package ro.awebdesign.brickpilot.drive

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Legătura dintre comenzile de mers și porturile hubului.
 * Tipul 1: portul A e motorul stâng, portul B e motorul drept, virează prin diferența de viteză.
 * Tipul 2: portul A e motorul de direcție din față, portul B e motorul de tracțiune.
 */
object Drivetrain {

    enum class VehicleType { DIFFERENTIAL, STEERING }

    class PortSpeeds(val a: Int, val b: Int)

    /** Tipul 2: unghiul roților -1 (stânga) .. 1 (dreapta) și viteza de tracțiune. */
    class SteerDrive(val steer: Float, val speed: Int)

    /** Tipul 2: poziția motorului A în grade de encoder și viteza motorului B. */
    class SteerPorts(val steerPosition: Int, val speedB: Int)

    /** left = forward + turn, right = forward - turn, normalizat la 100. */
    fun mix(d: Drive, invertLeft: Boolean, invertRight: Boolean): Motors {
        var l = (d.forward + d.turn).toFloat()
        var r = (d.forward - d.turn).toFloat()
        val m = max(abs(l), abs(r))
        if (m > 100f) {
            l = l * 100f / m
            r = r * 100f / m
        }
        val li = l.roundToInt().let { if (invertLeft) -it else it }
        val ri = r.roundToInt().let { if (invertRight) -it else it }
        return Motors(li, ri)
    }

    /** turn > 0 virează la dreapta: roata stângă (A) merge mai repede decât cea dreaptă (B). */
    fun toPorts(d: Drive, invertA: Boolean, invertB: Boolean): PortSpeeds {
        val m = mix(d, invertLeft = invertA, invertRight = invertB)
        return PortSpeeds(a = m.left, b = m.right)
    }

    /**
     * Aceeași comandă pentru o mașină cu direcție. Raportul turn/forward dă curbura, ca la tipul 1,
     * deci nu depinde de viteza aleasă. Mersul înapoi inversează direcția, ca mașina să se rotească
     * tot în sensul cerut.
     */
    fun toSteering(d: Drive, gain: Float = DEFAULT_STEER_GAIN): SteerDrive {
        if (d.forward == 0) {
            if (d.turn == 0) return SteerDrive(0f, 0)
            // Nu se poate roti pe loc: dă înapoi cu roțile bracate invers, ca la o întoarcere din trei mișcări
            return SteerDrive(-sign(d.turn.toFloat()), -(abs(d.turn) * SPIN_REVERSE).roundToInt())
        }
        // O mașină cu direcție virează mai larg decât una diferențială la aceeași comandă; gain compensează
        val steer = (d.turn.toFloat() / d.forward * gain).coerceIn(-1f, 1f)
        return SteerDrive(steer, d.forward.coerceIn(-100, 100))
    }

    fun toSteerPorts(
        d: Drive, range: SteeringRange, invertA: Boolean, invertB: Boolean,
        gain: Float = DEFAULT_STEER_GAIN
    ): SteerPorts {
        return steerPorts(toSteering(d, gain), range, invertA, invertB)
    }

    fun steerPorts(s: SteerDrive, range: SteeringRange, invertA: Boolean, invertB: Boolean): SteerPorts {
        val steer = if (invertA) -s.steer else s.steer
        return SteerPorts(
            steerPosition = range.center + (steer * range.half).roundToInt(),
            speedB = if (invertB) -s.speed else s.speed
        )
    }

    // Rotirea pe loc devine mers înapoi mai lent decât viteza ei
    const val SPIN_REVERSE = 0.6f

    // Sliderul „Steer” din tipul 2, în procente
    const val DEFAULT_STEER_GAIN = 1.8f
}
