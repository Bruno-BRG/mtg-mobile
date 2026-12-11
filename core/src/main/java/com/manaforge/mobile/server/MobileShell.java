package com.manaforge.mobile.server;

/**
 * The phone's own controls, added to the ManaForge web UI without changing it: index.html gets one script, which
 * draws a status chip and a panel (connection, sync, images, updates) over the page. The UI itself stays the
 * server's, so the phone never carries a second copy of the table to keep in step.
 */
final class MobileShell {

    static final String SCRIPT_PATH = "/api/mobile/shell.js";

    private MobileShell() {}

    static String inject(String html) {
        String tag = "<script src=\"" + SCRIPT_PATH + "\" defer></script>";
        int head = html.indexOf("</head>");
        return head < 0 ? html + tag : html.substring(0, head) + tag + html.substring(head);
    }
}
