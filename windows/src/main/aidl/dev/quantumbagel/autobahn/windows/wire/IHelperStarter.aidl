// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.wire;

import android.os.Bundle;

/**
 * The one-shot starter that Shizuku runs for the app as a UserService (in Shizuku's identity, normally the shell user).
 * It runs the same launcher as the computer command, `CLASSPATH=<apk> app_process / CompanionMain`, returns what the
 * launcher printed and its exit status, and then ends its own process. It answers only the app's uid and starts only
 * the APK it was itself loaded from.
 */
interface IHelperStarter {
    /** Starts the helper from [apkPath]. Wire.STARTER_KEY_*: status, the launcher's lines, a refusal. Blocks up to ~30 s. */
    Bundle start(String apkPath) = 1;

    /** Shizuku's conventional destroy transaction (16777115 on the wire): ends this process. */
    void destroy() = 16777114;
}
