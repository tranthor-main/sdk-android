package com.tranthor.inapp

/**
 * The outbox of what happened to in-app items: on disk, at most 500 reports or 7 days, sent in batches of one customer.
 * The owning client does the sending.
 */
internal class InAppReportQueue(private val files: InAppFiles) {
    enum class Disposition {
        /** Accepted, or refused for good: the batch is finished with. */
        REMOVE,
        /** Try again after a backoff. */
        RETRY,
    }

    private val reports = ArrayList(files.loadReports())

    val size: Int get() = reports.size
    val isEmpty: Boolean get() = reports.isEmpty()

    fun add(report: InAppReport, now: Long) {
        reports.add(report)
        trim(now)
        files.saveReports(reports)
    }

    /** The next batch to send: the oldest reports of one customer, skipping customers in [skipping]. */
    fun batch(now: Long, skipping: Set<InAppCustomer>): List<InAppReport> {
        if (trim(now)) files.saveReports(reports)
        val first = reports.firstOrNull { it.customer !in skipping } ?: return emptyList()
        return reports.asSequence().filter { it.customer == first.customer }.take(BATCH_SIZE).toList()
    }

    fun remove(batch: List<InAppReport>) {
        val ids = batch.mapTo(HashSet()) { it.eventId }
        if (reports.removeAll { it.eventId in ids }) files.saveReports(reports)
    }

    fun removeAll(which: (InAppCustomer) -> Boolean) {
        if (reports.removeAll { which(it.customer) }) files.saveReports(reports)
    }

    private fun trim(now: Long): Boolean {
        var changed = reports.removeAll { now - it.at > MAXIMUM_AGE_MS }
        while (reports.size > MAXIMUM) { reports.removeAt(0); changed = true }
        return changed
    }

    companion object {
        const val MAXIMUM = 500
        const val MAXIMUM_AGE_MS = 7L * 86_400_000
        const val BATCH_SIZE = 100

        /**
         * Remove the batch on 2xx and on any 4xx except 408, 425 and 429; retry those and 5xx. A 404 is a 4xx like the
         * others, with `in_app_disabled` or without.
         */
        fun disposition(status: Int): Disposition = when {
            status in 200..299 -> Disposition.REMOVE
            status == 408 || status == 425 || status == 429 -> Disposition.RETRY
            status in 400..499 -> Disposition.REMOVE
            else -> Disposition.RETRY
        }
    }
}
