package desktop.auth

/** Opens single `/proxy/…` addresses to someone who holds no session. */
object StreamTickets {
    private val secret = Secrets.random()

    /**
     * Opens the one `/proxy/{token}/{url}` address [path] over loopback, and nothing else. The token in it isn't enough to go
     * by: the proxy fetches any address under it, with the headers it was registered with. A file name after it is for show.
     */
    fun of(path: String): String = Secrets.sha256("$secret:${path.split('/').take(4).joinToString("/")}")
}
