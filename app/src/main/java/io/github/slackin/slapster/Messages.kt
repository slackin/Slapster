package io.github.slackin.slapster

import androidx.annotation.StringRes
import io.github.slackin.slapster.files.FileJob
import io.github.slackin.slapster.source.SourceException.Reason

@get:StringRes
val Reason.message: Int
    get() = when (this) {
        Reason.WRONG_LOGIN -> R.string.error_wrong_login
        Reason.GUEST_REFUSED -> R.string.error_guest_refused
        Reason.ACCOUNT_BLOCKED -> R.string.error_account_blocked
        Reason.UNREACHABLE -> R.string.error_unreachable
        Reason.SHARES_HIDDEN -> R.string.error_shares_hidden
        Reason.NFS_REFUSED -> R.string.error_nfs_refused
        Reason.NFS_VERSION -> R.string.error_nfs_version
        Reason.HOST_KEY_NEW -> R.string.error_host_key_new
        Reason.HOST_KEY_CHANGED -> R.string.error_host_key_changed
        Reason.KEY_NEEDED -> R.string.error_key_needed
        Reason.KEY_REFUSED -> R.string.error_key_refused
        Reason.WRONG_PASSPHRASE -> R.string.error_wrong_passphrase
        Reason.TURNED_AWAY -> R.string.error_turned_away
        Reason.SSH_OUTDATED -> R.string.error_ssh_outdated
        Reason.SFTP_MISSING -> R.string.error_sftp_missing
        Reason.ACCESS_DENIED -> R.string.error_access_denied
        Reason.NOT_FOUND -> R.string.error_not_found
        Reason.FILE_CHANGED -> R.string.error_file_changed
        Reason.SERVER_ERROR -> R.string.error_server
    }

/** What is being done, such as "Moving". */
@get:StringRes
val FileJob.title: Int
    get() = when (this) {
        is FileJob.Delete -> R.string.deleting
        is FileJob.Transfer -> if (isMove) R.string.moving else R.string.copying
    }
