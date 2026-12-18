package eu.kanade.presentation.util

import android.content.Context
import aniyomi.core.common.torrent.DisabledTorrServerException
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.SourceBudgetExceededException
import eu.kanade.tachiyomi.util.system.isOnline
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.data.source.NoResultsException
import tachiyomi.domain.source.model.SourceNotInstalledException
import tachiyomi.i18n.MR
import tachiyomi.i18n.aniyomi.AYMR
import java.net.UnknownHostException

context(context: Context)
val Throwable.formattedMessage: String
    get() {
        when (this) {
            is DisabledTorrServerException -> return context.stringResource(AYMR.strings.torrserver_disabled)
            is HttpException -> return context.stringResource(MR.strings.exception_http, code)
            is UnknownHostException -> {
                return if (!context.isOnline()) {
                    context.stringResource(MR.strings.exception_offline)
                } else {
                    context.stringResource(MR.strings.exception_unknown_host, message ?: "")
                }
            }

            is NoResultsException -> return context.stringResource(MR.strings.no_results_found)
            // AM (A_BROWSE_HAS_A_REQUEST_BUDGET): a request that was never made,
            // so it says so rather than reading as a source failure.
            // AM (A_A_BUDGET_WAIT_COUNTS_ITSELF_DOWN): and it names the wait in
            // whole seconds rather than printing a Duration, which rendered as
            // "41.918317792s" - a figure with six digits of precision about a
            // number that is only true at the instant it is read.
            is SourceBudgetExceededException -> return context.pluralStringResource(
                AYMR.plurals.exception_source_request_budget,
                retrySeconds,
                retrySeconds,
            )
            is SourceNotInstalledException -> return context.stringResource(MR.strings.loader_not_implemented_error)
        }
        return when (val className = this::class.simpleName) {
            "Exception", "IOException" -> message ?: className
            else -> "$className: $message"
        }
    }
