package com.tranthor.inapp

internal class InAppTapReport(val type: InAppReportType, val buttonId: String? = null, val reason: InAppDismissReason? = null)

/**
 * What a tap means for the reports: the one place that decides it. A button that only closes, such as "Not now", is a
 * dismissal that keeps its button id; a tap that goes somewhere is a click, and a tap on something with no action is
 * not. A card tapped for anything but closing is also read.
 */
internal fun tapReports(item: InAppItem, button: InAppButton?, link: String? = null): List<InAppTapReport> {
    if (link == null && button != null && button.action == InAppAction.Dismiss) {
        return listOf(InAppTapReport(InAppReportType.DISMISSED, button.id, InAppDismissReason.CLOSE_BUTTON))
    }
    val reports = ArrayList<InAppTapReport>(2)
    if (button != null || link != null || item.content.tapAction != null) reports.add(InAppTapReport(InAppReportType.CLICKED, button?.id))
    if (item.kind == InAppKind.CARD) reports.add(InAppTapReport(InAppReportType.READ))
    return reports
}
