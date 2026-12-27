// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

/**
 * Stable test tags of the first-launch flow, exposed as resource ids, so instrumented tests walk the flow without
 * depending on its words.
 */
object SetupTags {
    const val WHERE_DEVICE = "setup_where_device"
    const val WHERE_CAR = "setup_where_car"
    const val BACK = "setup_back"

    /** The one primary action of a step (Continue, Skip for now, Go to Home). */
    const val PRIMARY = "setup_primary"
    const val MORE_CAR_SETTINGS = "setup_more_car_settings"

    /** The optional links on the layout step. */
    const val EXTRA_ASSISTANT = "setup_extra_assistant"
    const val MORE_SETUP = "setup_more"

    const val CERTIFICATE_IMPORT = "certificate_import"
    const val CERTIFICATE_CREATE = "certificate_create"
    const val CERTIFICATE_P12 = "certificate_p12"
    const val CERTIFICATE_PEM = "certificate_pem"

    /** A choice on the layout step: [LayoutChoice.key] (a starter's id, or "keep"). */
    fun layout(key: String): String = "setup_layout_$key"
}
