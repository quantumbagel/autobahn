# SPDX-License-Identifier: GPL-3.0-or-later
# Two classes are started by name from outside the app. Everything they use is kept because they use it: the companion
# runs the same APK, so nothing between it and the app goes by a name R8 could change.
# app_process starts the companion (Wire.MAIN_CLASS, EnableGuide.deviceCommand).
-keep class dev.quantumbagel.autobahn.windows.companion.CompanionMain { public static void main(java.lang.String[]); }
# Shizuku makes the starter in a process of its own, with this constructor, and calls it over IHelperStarter's binder.
-keep class dev.quantumbagel.autobahn.windows.companion.HelperStarterService { public <init>(android.content.Context); }
# Shizuku's provider is named in the manifest (kept by aapt), and its library keeps BinderContainer's CREATOR. The
# Shizuku server sends the binder and talks to the client over moe.shizuku.server.* AIDL stubs, which R8 sees as used.
