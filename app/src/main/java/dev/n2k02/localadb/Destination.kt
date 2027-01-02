package dev.n2k02.localadb

/** Four main tabs plus Settings subpages. Quit is an action, not a page. */
internal enum class Page { HOME, APPS, ADB, COMMAND_LIBRARY, SETTINGS, ADB_CONNECTION, STARTUP, INSTALL_HISTORY, UPDATES }

internal object Navigation {
    fun selectTab(page: Page, tab: Page): Page {
        require(tab in listOf(Page.HOME, Page.APPS, Page.ADB, Page.SETTINGS))
        return tab
    }

    fun back(page: Page): Page = when (page) {
        Page.ADB_CONNECTION, Page.STARTUP, Page.INSTALL_HISTORY, Page.UPDATES -> Page.SETTINGS
        Page.COMMAND_LIBRARY -> Page.ADB
        Page.APPS, Page.ADB, Page.SETTINGS, Page.HOME -> Page.HOME
    }
}
