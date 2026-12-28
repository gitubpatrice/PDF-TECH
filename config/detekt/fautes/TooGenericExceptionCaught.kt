// attendu : TooGenericExceptionCaught
// Même nommé `ignored`, que detekt exempte par défaut (R-22).

fun attempt(block: () -> Unit): Boolean = try {
    block()
    true
} catch (ignored: Exception) {
    ignored.message == null
}
