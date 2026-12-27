<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:car` wireless setup

`WirelessAttempt` uses Bluetooth RFCOMM service UUID `4de17a00-52cb-11e6-bdf4-0800200c9a66` from
[WirelessAndroidAutoDongle (MIT)](https://github.com/nisargjhaveri/WirelessAndroidAutoDongle/blob/ef645221ec28e87361391b9bdcf27e31ff48cb6f/aa_wireless_dongle/package/aawg/src/bluetoothHandler.cpp)
and [AARE (GPLv3)](https://github.com/prototux/AARE/blob/641432555605df0f00dc1f5af25329965b5cd5dc/app/src/main/java/net/prototux/aare/transport/wireless/WirelessConnector.kt#L67-L70).
Only the UUID was used. [link/PROVENANCE.md](../link/PROVENANCE.md) covers the rest of the wireless setup.

`WirelessPairing` uses the same UUID for an optional two-minute SDP compatibility test. One receiver's [classifier
change](https://github.com/F-e-n-y-x/CarLink/commit/0b89bd22a2a7c600826468f1dffe8c0dafda3abf) (CarLink, AGPLv3)
describes checking the mobile peer for that service. It doesn't tell us whether a phone-side record is required, whether
WPP can be inbound or how Honda receivers behave. Some Android Auto phones don't publish the service. [AARE's cached
service
check](https://github.com/prototux/AARE/blob/111c2e4676947b517b9b7789b97b1a4bd69c41df/app/src/main/java/net/prototux/aare/transport/wireless/WirelessConnector.kt#L434-L436)
(GPLv3) reports a byte-reversed representation; Autobahn accepts it only for the picker hint. The rest is
our own.
