// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.wire;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.view.Surface;

/**
 * What Autobahn may ask of the App windows companion. This is the whole interface: every call names a pane that
 * Autobahn created (paneId + generation) and nothing else. The companion answers only the Autobahn app's uid.
 * Status codes are Wire.OK / Wire.ERR_*; details of a failure also arrive as an EV_ERROR pane event.
 */
interface IWindowsCompanion {
    /** Companion version, protocol, uid, pid, sdk and capabilities (Wire.KEY_*). */
    Bundle info();

    /**
     * Creates the pane's virtual display, rendering into [surface] (width x height px at densityDpi), and starts
     * [packageName]'s launcher activity on it, or [className] of that package when it is not null. [onCar]: the surface
     * is part of the car's picture, so carConnected is about this pane (protocol 7).
     */
    int openPane(int paneId, int generation, in Surface surface, int width, int height, int densityDpi,
            String packageName, String className, boolean onCar);

    /** Points the pane's display at a new surface, or at none (null: the pane is suspended, its app keeps its task). */
    int setSurface(int paneId, int generation, in Surface surface, int width, int height, int densityDpi, boolean onCar);

    /** New size and density of the pane's display. */
    int resize(int paneId, int generation, int width, int height, int densityDpi);

    /**
     * One touch event inside the pane, in the display's pixels. [coords] holds x, y, pressure, size per pointer,
     * in the order of [pointerIds]. Only touch actions are accepted.
     */
    oneway void touch(int paneId, int generation, int action, long downTime, long eventTime,
            in int[] pointerIds, in float[] coords);

    /** Gives the app shown in the pane key focus, so the on-screen keyboard opens for it inside the pane. */
    int focus(int paneId, int generation);

    /** Sends Back to the pane's app. */
    int back(int paneId, int generation);

    /**
     * One edge of a key that moves the focus in the pane's app or presses what has it (Tab, the four directions, their
     * centre, Enter; only Shift may be held). Every other key is refused (protocol 6).
     */
    int key(int paneId, int generation, int action, long downTime, long eventTime, int keyCode, int metaState);

    /** Moves the task on top of one pane's display onto another pane's display. */
    int moveTask(int fromPaneId, int fromGeneration, int toPaneId, int toGeneration);

    /**
     * Removes the pane's tasks and its display. [unneeded]: nobody waits for the app any more. If it was just starting and opens
     * in front of Autobahn on the phone instead, Autobahn comes back to the front (protocol 10).
     */
    int closePane(int paneId, int generation, boolean unneeded);

    /** Live displays, panes and tasks of this companion, and how many calls it refused (Wire.KEY_*). */
    Bundle liveCounts();

    /** Releases every pane and ends the companion process. */
    void exit();

    /**
     * The pane's picture is one plain dark colour. Answers with an EV_PICTURE event whether the app on top forbids being
     * shown (its window is marked secure). Only reads the window list; changes nothing (protocol 4).
     */
    oneway void explainPicture(int paneId, int generation);

    /**
     * Hands [link], a map link (`geo:` and the map apps' own schemes, nothing else), to the app this pane was opened
     * for, on the pane's display. ERR_UNSUPPORTED: that app does not take this kind of link (protocol 6).
     */
    int openLink(int paneId, int generation, String link);

    /**
     * Has the app this pane was opened for search for [words], on the pane's display. Only the words are the caller's: the companion makes
     * the request itself, and only for a search the app offers to every other app. ERR_UNSUPPORTED: it offers none (protocol 9).
     */
    int search(int paneId, int generation, String words);

    /**
     * A car is connected: its picture is Autobahn's own display [carDisplay], and [may] (a CarMay) is what the person lets it do while
     * the phone is locked. Null: none is any more, and no input gets into the apps of its windows behind the lock when this returns. The
     * companion decides (LockRule) and answers with onWhileLocked and [call], every time (protocol 8). It never unlocks the phone.
     */
    int carConnected(String carDisplay, String may, int call);

    /**
     * Connects this app's own accessibility service [service] ("package/class") again, which Android left half connected after an
     * update. Only one that the person turned on and Android waits for (ServiceRepair). True: it is connected. Takes seconds (protocol 8).
     */
    boolean reconnectAccessibility(String service);

    /**
     * What the phone's apps play, as 16-bit PCM for the car, and no longer on the phone's own speaker until the reader
     * closes the pipe. A new call ends the last one. Null: not on this Android. Meanwhile music stays off Bluetooth for the
     * paired car at carBluetooth, if there is one.
     */
    @nullable ParcelFileDescriptor carSound(int sampleRate, int channels, @nullable String carBluetooth);
}
