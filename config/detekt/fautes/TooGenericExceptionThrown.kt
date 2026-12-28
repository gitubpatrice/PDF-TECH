// attendu : TooGenericExceptionThrown
// Un moteur rend ses refus en valeurs (R-11).

fun refuse(reason: String): Nothing = throw RuntimeException(reason)
