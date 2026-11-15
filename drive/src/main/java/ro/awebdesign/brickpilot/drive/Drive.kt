package ro.awebdesign.brickpilot.drive

/**
 * Comanda de mers comună tuturor comportamentelor (evitare, linie, obiect):
 * forward -100..100 (înainte > 0), turn -100..100 (dreapta > 0).
 * Drivetrain o transformă în viteze pentru porturile hubului, după tipul mașinii.
 */
data class Drive(val forward: Int, val turn: Int) {
    companion object {
        val STOP = Drive(0, 0)
    }
}

/** Vitezele roților stânga / dreapta, -100..100, după amestecul diferențial. */
data class Motors(val left: Int, val right: Int)
