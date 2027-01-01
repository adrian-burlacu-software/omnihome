package android.util
object Log {
    fun i(tag: String, message: String) = System.err.println("$tag $message")
    fun w(tag: String, message: String, error: Throwable? = null) {
        i(tag, message)
        error?.printStackTrace()
    }
}
