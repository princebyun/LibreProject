package com.libreproject.feature.basestudio

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.libreproject.core.model.OdbSqlNoticeKind
import com.libreproject.core.model.OdbSqlQueryResult

/** What came of the statement, in the user's words. */
@Composable
internal fun OdbSqlQueryResult.noticeText(): String {
    val notice = notice ?: return stringResource(R.string.base_sql_failed)
    return stringResource(notice.kind.textRes, *notice.args.toTypedArray())
}

@get:StringRes
internal val OdbSqlNoticeKind.textRes: Int
    get() = when (this) {
        OdbSqlNoticeKind.EMPTY -> R.string.base_sql_notice_empty
        OdbSqlNoticeKind.UNTERMINATED_QUOTE -> R.string.base_sql_notice_unterminated_quote
        OdbSqlNoticeKind.MULTIPLE_STATEMENTS -> R.string.base_sql_notice_multiple_statements
        OdbSqlNoticeKind.UNSUPPORTED_COMMAND -> R.string.base_sql_notice_unsupported_command
        OdbSqlNoticeKind.INVALID_SYNTAX -> R.string.base_sql_notice_invalid_syntax
        OdbSqlNoticeKind.TABLE_NOT_FOUND -> R.string.base_sql_notice_table_not_found
        OdbSqlNoticeKind.INVALID_WHERE -> R.string.base_sql_notice_invalid_where
        OdbSqlNoticeKind.UNKNOWN_COLUMN -> R.string.base_sql_notice_unknown_column
        OdbSqlNoticeKind.VALUE_COUNT -> R.string.base_sql_notice_value_count
        OdbSqlNoticeKind.UNSUPPORTED_VALUE -> R.string.base_sql_notice_unsupported_value
        OdbSqlNoticeKind.DUPLICATE_KEY -> R.string.base_sql_notice_duplicate_key
        OdbSqlNoticeKind.INVALID_ASSIGNMENT -> R.string.base_sql_notice_invalid_assignment
        OdbSqlNoticeKind.TABLE_EXISTS -> R.string.base_sql_notice_table_exists
        OdbSqlNoticeKind.INVALID_COLUMN -> R.string.base_sql_notice_invalid_column
        OdbSqlNoticeKind.DUPLICATE_COLUMN -> R.string.base_sql_notice_duplicate_column
        OdbSqlNoticeKind.NO_COLUMNS -> R.string.base_sql_notice_no_columns
        OdbSqlNoticeKind.ROWS_RETURNED -> R.string.base_sql_notice_rows_returned
        OdbSqlNoticeKind.ROWS_INSERTED -> R.string.base_sql_notice_rows_inserted
        OdbSqlNoticeKind.ROWS_UPDATED -> R.string.base_sql_notice_rows_updated
        OdbSqlNoticeKind.ROWS_DELETED -> R.string.base_sql_notice_rows_deleted
        OdbSqlNoticeKind.TABLE_CREATED -> R.string.base_sql_notice_table_created
        OdbSqlNoticeKind.TABLE_CREATED_WITHOUT_CONSTRAINTS -> R.string.base_sql_notice_table_created_without_constraints
    }
