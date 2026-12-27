# SPDX-License-Identifier: GPL-3.0-or-later
# The companion is started by name with app_process, so nothing in the app references its entry point.
-keep class dev.quantumbagel.autobahn.windows.companion.CompanionMain { public static void main(java.lang.String[]); }
-keep class dev.quantumbagel.autobahn.windows.companion.** { *; }
-keep class dev.quantumbagel.autobahn.windows.wire.** { *; }
# The Shizuku starter: Shizuku creates it by class name, with its (Context) constructor, in Shizuku's own process, and
# calls it through the IHelperStarter stub (both are also inside the two rules above; named here so they are not lost).
-keep class dev.quantumbagel.autobahn.windows.companion.HelperStarterService { public <init>(android.content.Context); *; }
-keep class dev.quantumbagel.autobahn.windows.wire.IHelperStarter { *; }
-keep class dev.quantumbagel.autobahn.windows.wire.IHelperStarter$* { *; }
# Shizuku's provider is named in the manifest (kept by aapt), and its library keeps BinderContainer's CREATOR. The
# Shizuku server sends the binder and talks to the client over moe.shizuku.server.* AIDL stubs, which R8 sees as used.
