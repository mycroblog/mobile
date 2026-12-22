package dev.mycroblog.feature.notifications.impl

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import org.junit.rules.ExternalResource

/** Counts how often each composable function is run, and not skipped because nothing it shows has changed. */
@OptIn(InternalComposeTracingApi::class)
class Drawn : ExternalResource() {
    private val names = mutableListOf<String>()

    override fun before() = Composer.setTracer(object : CompositionTracer {
        override fun isTraceInProgress() = true
        override fun traceEventEnd() = Unit
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
            names += info.substringBefore(" (").substringAfterLast('.')
        }
    })

    override fun after() = Composer.setTracer(null)

    fun reset() = names.clear()

    fun count(name: String) = names.count { it == name }
}
