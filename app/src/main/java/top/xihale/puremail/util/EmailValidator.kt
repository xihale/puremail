package top.xihale.puremail.util

fun isValidEmailAddress(raw: String): Boolean {
    val email = raw.trim()
    val at = email.indexOf('@')
    return at > 0 &&
        at < email.lastIndex &&
        email.indexOf('@', at + 1) == -1 &&
        email.indexOf('.', at) > at + 1 &&
        email.lastIndexOf('.') < email.lastIndex &&
        !email.any(Char::isWhitespace)
}
