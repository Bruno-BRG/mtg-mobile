package com.manaforge.mobile.server;

/**
 * The phone's own controls, added to the ManaForge web UI without changing it: index.html gets one script, which
 * draws a status chip and a panel (connection, sync, images, updates) over the page. The UI itself stays the
 * server's, so the phone never carries a second copy of the table to keep in step.
 *
 * Before it, a line the UI reads at load: the page is in the app (html[data-mobile-app], for the few styles that make
 * room for the chip) and the server's address (window.__manaforgeServer), since the page's own origin is the phone's
 * loopback and a table invite must point at the server.
 */
final class MobileShell {

    static final String SCRIPT_PATH = "/api/mobile/shell.js";

    private MobileShell() {}

    static String inject(String html, String serverUrl) {
        String server = serverUrl == null ? "null" : Json.write(serverUrl).replace("<", "\\u003c");
        String tag = "<script>document.documentElement.setAttribute('data-mobile-app','');window.__manaforgeServer="
                + server + ";</script><script src=\"" + SCRIPT_PATH + "\" defer></script>";
        int head = html.indexOf("</head>");
        return head < 0 ? html + tag : html.substring(0, head) + tag + html.substring(head);
    }
}
