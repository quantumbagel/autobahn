// SPDX-License-Identifier: GPL-3.0-or-later
package android.os;

/** Compose's runtime traces every composition, and Android's own class only throws in a local test. */
public final class Trace {
    public static void beginSection(String name) {}

    public static void endSection() {}
}
