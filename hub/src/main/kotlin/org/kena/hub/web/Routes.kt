package org.kena.hub.web

/** Every address the pages answer to, and who may use it. */
internal val routes: List<Route> =
    accountRoutes + homeRoutes + learnerRoutes + groupRoutes + cardRoutes + peopleRoutes + phoneRoutes + carriedRoutes +
        codeRoutes + importRoutes + registerRoutes + reviewRoutes + problemRoutes + packRoutes + backupRoutes
