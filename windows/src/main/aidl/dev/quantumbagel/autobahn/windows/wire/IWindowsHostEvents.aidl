// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.wire;

import android.os.Bundle;

/** What the companion tells Autobahn. One-way; Autobahn answers only the shell uid. */
oneway interface IWindowsHostEvents {
    /** A typed event (Wire.EV_*) for one generation of one pane; [data] holds its fields (Wire.KEY_*). */
    void onPaneEvent(int paneId, int generation, int kind, in Bundle data);

    /** The companion is about to end, and why. */
    void onCompanionExiting(String reason);

    /**
     * Sent once per connection, after the companion has the app's event channel and admits its calls: from now on a
     * call is executed and its events arrive. The app reports App windows as on only after this (protocol 2).
     */
    void onCompanionReady();

    /**
     * What the companion made of carConnected number [call], and again each time that changes: the name of a WhileLocked, and of the
     * LockBar that keeps the phone closed beyond its lock (protocol 8).
     */
    void onWhileLocked(String state, String bar, int call);
}
