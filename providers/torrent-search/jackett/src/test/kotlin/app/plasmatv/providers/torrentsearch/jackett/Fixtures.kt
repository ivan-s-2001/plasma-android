package app.plasmatv.providers.torrentsearch.jackett


internal fun fixture(path: String): String =
    requireNotNull(object {}.javaClass.classLoader.getResource("fixtures/$path")) { "missing fixture $path" }
        .readText()
