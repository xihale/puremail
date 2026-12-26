package top.xihale.puremail.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import top.xihale.puremail.core.Address
import top.xihale.puremail.util.isValidEmailAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local-only reader for Android device contacts (`ContactsContract`).
 *
 * Device contacts are queried strictly on-device for compose autocomplete and never uploaded
 * or persisted into the Rust SQLite `correspondent` table.
 */
interface DeviceContactsRepository {
    fun hasReadContactsPermission(): Boolean

    suspend fun searchContacts(
        query: String,
        limit: Int = DEFAULT_CONTACT_SEARCH_LIMIT,
    ): List<Address>

    suspend fun resolvePickedContact(contactUri: Uri): Address?

    companion object {
        const val DEFAULT_CONTACT_SEARCH_LIMIT = 8
    }
}

object NoOpDeviceContactsRepository : DeviceContactsRepository {
    override fun hasReadContactsPermission(): Boolean = false

    override suspend fun searchContacts(
        query: String,
        limit: Int,
    ): List<Address> = emptyList()

    override suspend fun resolvePickedContact(contactUri: Uri): Address? = null
}

class AndroidDeviceContactsRepository(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DeviceContactsRepository {
    private val appContext = context.applicationContext

    override fun hasReadContactsPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED

    override suspend fun searchContacts(
        query: String,
        limit: Int,
    ): List<Address> {
        val trimmed = query.trim()
        if (trimmed.length < 2 || limit <= 0 || !hasReadContactsPermission()) {
            return emptyList()
        }
        return withContext(ioDispatcher) {
            val cancellationSignal = CancellationSignal()
            val queryFinished = AtomicBoolean(false)
            val cancelWatcher =
                launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    suspendCancellableCoroutine<Nothing> { cont ->
                        cont.invokeOnCancellation {
                            if (!queryFinished.get()) {
                                cancellationSignal.cancel()
                            }
                        }
                    }
                }
            try {
                val queryUri = buildContactFilterUri(trimmed, limit)
                val projection =
                    arrayOf(
                        ContactsContract.CommonDataKinds.Email.ADDRESS,
                        ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                    )
                val selection =
                    "${ContactsContract.CommonDataKinds.Email.ADDRESS} IS NOT NULL " +
                        "AND ${ContactsContract.CommonDataKinds.Email.ADDRESS} != ''"
                val sortOrder =
                    "${ContactsContract.CommonDataKinds.Email.IS_SUPER_PRIMARY} DESC, " +
                        "${ContactsContract.CommonDataKinds.Email.IS_PRIMARY} DESC, " +
                        "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE NOCASE ASC"

                val results = ArrayList<Address>(limit)
                val seenEmails = HashSet<String>(limit)

                val cursor =
                    appContext.contentResolver.query(
                        queryUri,
                        projection,
                        selection,
                        null,
                        sortOrder,
                        cancellationSignal,
                    )
                if (cursor != null) {
                    try {
                        val emailIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                        val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                        if (emailIdx >= 0) {
                            while (cursor.moveToNext() && results.size < limit) {
                                val rawEmail = cursor.getString(emailIdx)?.trim().orEmpty()
                                if (rawEmail.isEmpty() || !isValidEmailAddress(rawEmail)) continue
                                val normalizedKey = rawEmail.lowercase()
                                if (!seenEmails.add(normalizedKey)) continue

                                val displayName =
                                    if (nameIdx >= 0) {
                                        cursor
                                            .getString(nameIdx)
                                            ?.trim()
                                            ?.takeIf { it.isNotEmpty() && !it.equals(rawEmail, ignoreCase = true) }
                                    } else {
                                        null
                                    }
                                results.add(Address(name = displayName, email = rawEmail))
                            }
                        }
                    } finally {
                        cursor.close()
                    }
                }
                results
            } catch (e: OperationCanceledException) {
                throw CancellationException("Device contacts query cancelled", e)
            } catch (_: SecurityException) {
                emptyList()
            } finally {
                queryFinished.set(true)
                cancelWatcher.cancel()
            }
        }
    }

    override suspend fun resolvePickedContact(contactUri: Uri): Address? =
        withContext(ioDispatcher) {
            try {
                // First try reading directly from an Email Data URI returned by the email picker
                // (works with zero READ_CONTACTS permission because the picker grants URI access).
                val directAddress =
                    appContext.contentResolver
                        .query(
                            contactUri,
                            arrayOf(
                                ContactsContract.CommonDataKinds.Email.ADDRESS,
                                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                            ),
                            null,
                            null,
                            null,
                        )?.use { cursor ->
                            val emailIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                            val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                            if (emailIdx >= 0 && cursor.moveToFirst()) {
                                val rawEmail = cursor.getString(emailIdx)?.trim().orEmpty()
                                if (rawEmail.isNotEmpty() && isValidEmailAddress(rawEmail)) {
                                    val displayName =
                                        if (nameIdx >= 0) {
                                            cursor
                                                .getString(nameIdx)
                                                ?.trim()
                                                ?.takeIf { it.isNotEmpty() && !it.equals(rawEmail, ignoreCase = true) }
                                        } else {
                                            null
                                        }
                                    Address(name = displayName, email = rawEmail)
                                } else {
                                    null
                                }
                            } else {
                                null
                            }
                        }
                if (directAddress != null) return@withContext directAddress

                // Fallback when a Contacts URI is returned and READ_CONTACTS is granted.
                if (!hasReadContactsPermission()) return@withContext null
                val contactId =
                    appContext.contentResolver
                        .query(
                            contactUri,
                            arrayOf(ContactsContract.Contacts._ID),
                            null,
                            null,
                            null,
                        )?.use { cursor ->
                            val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
                            if (idIdx >= 0 && cursor.moveToFirst()) cursor.getString(idIdx) else null
                        } ?: return@withContext null

                val fallbackCursor =
                    appContext.contentResolver.query(
                        ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                        arrayOf(
                            ContactsContract.CommonDataKinds.Email.ADDRESS,
                            ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                        ),
                        "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
                        arrayOf(contactId),
                        "${ContactsContract.CommonDataKinds.Email.IS_SUPER_PRIMARY} DESC, " +
                            "${ContactsContract.CommonDataKinds.Email.IS_PRIMARY} DESC",
                    )
                if (fallbackCursor != null) {
                    try {
                        val emailIdx = fallbackCursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                        val nameIdx = fallbackCursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
                        if (emailIdx >= 0) {
                            while (fallbackCursor.moveToNext()) {
                                val rawEmail = fallbackCursor.getString(emailIdx)?.trim().orEmpty()
                                if (rawEmail.isEmpty() || !isValidEmailAddress(rawEmail)) continue
                                val displayName =
                                    if (nameIdx >= 0) {
                                        fallbackCursor
                                            .getString(nameIdx)
                                            ?.trim()
                                            ?.takeIf { it.isNotEmpty() && !it.equals(rawEmail, ignoreCase = true) }
                                    } else {
                                        null
                                    }
                                return@withContext Address(name = displayName, email = rawEmail)
                            }
                        }
                    } finally {
                        fallbackCursor.close()
                    }
                }
                null
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
}

private const val CONTACT_SEARCH_OVERSAMPLE_FACTOR = 4L
private const val MIN_CONTACT_SEARCH_SQL_LIMIT = 32L

internal fun buildContactFilterUri(
    trimmedQuery: String,
    limit: Int,
): Uri {
    val sqlLimit =
        maxOf(
            limit.toLong() * CONTACT_SEARCH_OVERSAMPLE_FACTOR,
            MIN_CONTACT_SEARCH_SQL_LIMIT,
        ).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    return ContactsContract.CommonDataKinds.Email.CONTENT_FILTER_URI
        .buildUpon()
        .appendEncodedPath(Uri.encode(trimmedQuery))
        .appendQueryParameter(ContactsContract.LIMIT_PARAM_KEY, sqlLimit.toString())
        .build()
}
