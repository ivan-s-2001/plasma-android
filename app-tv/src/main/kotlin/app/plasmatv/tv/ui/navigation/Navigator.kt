package app.plasmatv.tv.ui.navigation

/**
 * The only owner of the back stack (docs/25-navigation.md). Screens never touch the list: they
 * call [open] with a route ("follow a link"), the menu calls [section], Back calls [back].
 *
 * Stack shape: `[Home]`, `[Home, Section]`, or either of them followed by nested routes.
 * Any route, sections included, can be opened as a nested page (Настройки from an error on the
 * releases screen); Back then returns to the page it was opened from.
 */
class Navigator(private val stack: MutableList<Route>) {
    init { if (stack.firstOrNull() != Home) { stack.clear(); stack.add(Home) } }

    val top: Route get() = stack.last()

    /** Opens [route] on top of the current page. Opening the page that is already shown is a no-op. */
    fun open(route: Route) {
        if (top != route) stack.add(route)
    }

    /**
     * A phone launch replaces the old preparation/player entry and retains its return destination.
     * A releases list the user opened stays below; returns true then, so its torrent can be let go.
     */
    fun openFromRemote(route: Sources): Boolean {
        val previous = top as? Sources
        val replace = previous != null && (previous.auto || previous.resume || previous.remoteOperationId != null)
        val origin = if (replace)
            previous!!.playerOrigin else PlayerOrigin.Screen(top)
        if (replace) stack.removeAt(stack.lastIndex)
        open(route.copy(playerOrigin = origin))
        return previous != null && !replace
    }

    /**
     * Menu: shows [section] as a root page. Nested pages of the previous section are dropped, so
     * every menu item leads to the same place regardless of history. Главная keeps its state
     * because it is never removed.
     */
    fun section(section: Section) {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        if (section != Home) stack.add(section)
    }

    /**
     * Link from outside the app (`plasma://title/…`): the card opens right above Главная, so Back
     * from it leads to Главная whatever was open before. [cold]: the link started the app, so no app
     * screen is below the card and Back from it leaves the app (owner, 2026-11-29); a newer link
     * replacing such a card keeps that. A link to the card already shown keeps it.
     */
    fun openFromLink(card: Details, cold: Boolean = false) {
        val linked = stack.getOrNull(1) as? Details
        if (stack.size == 2 && linked?.mediaKey == card.mediaKey) return
        val fromLauncher = cold || linked?.fromLauncher == true
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        stack.add(card.copy(fromLauncher = fromLauncher))
    }

    /** Back on the current page leaves the app: the activity has to finish. */
    val exitsApp: Boolean get() = stack.size == 2 && (top as? Details)?.fromLauncher == true

    /** Returns false when there is nowhere to go back (Главная or [exitsApp]): the app closes. */
    fun back(): Boolean {
        if (stack.size <= 1 || exitsApp) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    /** Releases and files are states of the current page, so only a screen origin changes the stack. */
    fun returnFromPlayer(origin: PlayerOrigin) {
        if (origin !is PlayerOrigin.Screen) return
        val index = stack.indexOfLast { it == origin.route }
        if (index >= 0) while (stack.lastIndex > index) stack.removeAt(stack.lastIndex)
        else { back(); open(origin.route) }
    }

    /** A menu section shown as a root page (not opened as a nested page). */
    val atRootSection: Boolean get() = stack.size <= 2 && top is Section

    /** Menu item to highlight: the section the current page belongs to. */
    val currentSection: Section get() = stack.lastOrNull { it is Section } as Section? ?: Home
}
