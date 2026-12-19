package app.luma.twofa

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import javax.crypto.AEADBadTagException

internal enum class Panel { NONE, ADD, CAMERA, FORM, BACKUP, EXPORT, EXPORT_PROGRESS, IMPORT, PREVIEW }
internal class Draft(val temporary: Boolean, val qr: Account? = null, val original: Account? = null) {
    var name by mutableStateOf(qr?.name ?: original?.name.orEmpty())
    var label by mutableStateOf(qr?.label ?: original?.label.orEmpty())
    var secret by mutableStateOf("")
    fun forget() {
        secret = ""
        qr?.key?.fill(0)
    }
}

internal class AccountsModel(private val app: Application) : AndroidViewModel(app) {
    private val vault = Vault(app)
    var permanent by mutableStateOf(emptyList<Account>())
        private set
    var temporary by mutableStateOf(emptyList<Account>())
        private set
    var loaded by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var temporaryTab by mutableStateOf(false)
    var query by mutableStateOf("")
    var panel by mutableStateOf(Panel.NONE)
        private set
    var draft by mutableStateOf<Draft?>(null)
        private set
    var message by mutableStateOf("")
        private set
    var notice by mutableStateOf<Pair<Int, String>?>(null)
        private set
    var pendingCamera: Boolean? = null
    var pendingImage: Boolean? = null
    private var targetTemporary = false
    var pickingImport by mutableStateOf(false)
        private set
    private var importUri: Uri? = null
    private var exportPassword: CharArray? = null
    var preview by mutableStateOf<ImportPreview?>(null)
        private set

    init { load() }

    fun tell(text: String) {
        notice = ((notice?.first ?: 0) + 1) to text
    }

    private fun <T> work(failure: String, block: suspend () -> T, result: (T) -> Unit, error: (Exception) -> Unit = {}) {
        if (busy) return
        busy = true
        message = ""
        viewModelScope.launch {
            try {
                result(withContext(Dispatchers.IO) { block() })
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                error(e)
                if (failure.isNotBlank()) {
                    when (panel) {
                        Panel.FORM, Panel.BACKUP, Panel.EXPORT, Panel.EXPORT_PROGRESS, Panel.IMPORT, Panel.PREVIEW -> message = failure
                        else -> tell(failure)
                    }
                }
            } finally { busy = false }
        }
    }

    fun load() = work("Не удалось открыть хранилище", { vault.load() }, {
        permanent = it
        loaded = true
        failed = false
    }, { failed = true })

    fun showAdd() {
        if (busy) return
        targetTemporary = temporaryTab
        message = ""
        panel = Panel.ADD
    }

    fun source(): Boolean = targetTemporary

    fun camera(target: Boolean) {
        targetTemporary = target
        panel = Panel.CAMERA
    }

    fun manual() {
        draft = Draft(targetTemporary)
        message = ""
        panel = Panel.FORM
    }

    fun edit(account: Account, isTemporary: Boolean) {
        if (busy) return
        draft = Draft(isTemporary, original = account)
        message = ""
        panel = Panel.FORM
    }

    private fun acceptQr(account: Account, target: Boolean) {
        draft = Draft(target, qr = account)
        message = ""
        panel = Panel.FORM
    }

    fun qr(text: String, target: Boolean) {
        try {
            acceptQr(fromQr(text), target)
        } catch (_: Exception) {
            panel = Panel.ADD
            tell("QR не поддерживается. Нужен шестизначный аккаунт TOTP.")
        }
    }

    fun photo(uri: Uri, target: Boolean) {
        work("Не удалось прочитать QR с изображения. Проверьте формат TOTP и качество картинки.", {
            val text = QrImage.read(app.contentResolver, uri) ?: error("No QR")
            fromQr(text)
        }, { acceptQr(it, target) })
    }

    fun save() {
        val form = draft ?: return
        if (busy) return
        var newAccount: Account? = null
        var newBytes: ByteArray? = null
        try {
            val name = form.name.trim()
            val label = form.label.trim()
            if (name.isBlank()) {
                message = "Введите название аккаунта"
                return
            }
            if (name.length > 160 || label.length > 160 || (name + label).any(Char::isISOControl)) {
                message = "Проверьте название и подпись. До 160 знаков в каждом поле."
                return
            }
            if (form.original != null) {
                newAccount = form.original.withMetadata(name, label)
            } else {
                val key = form.qr?.key?.copyOf() ?: base32(form.secret)
                newBytes = key
                newAccount = Account(name, label, key, form.qr?.algorithm ?: Algorithm.SHA1, form.qr?.period ?: 30)
            }
        } catch (e: IllegalArgumentException) {
            newBytes?.fill(0)
            message = e.message ?: "Проверьте секретный ключ"
            return
        }
        val account = checkNotNull(newAccount)
        if (form.temporary) {
            temporary = if (form.original == null) temporary + account else temporary.replace(account)
            dismiss()
        } else if (loaded && (form.original != null || permanent.size < Backup.MAX_ACCOUNTS)) {
            val empty = permanent.isEmpty()
            work("Не удалось сохранить аккаунт. Проверьте доступность хранилища и свободное место.", {
                if (form.original == null) vault.add(listOf(account), empty) else vault.rename(account)
            }, {
                permanent = if (form.original == null) permanent + account else permanent.replace(account)
                resetPanel()
            }, { newBytes?.fill(0) })
        } else {
            newBytes?.fill(0)
            message = if (!loaded) "Хранилище недоступно" else "Достигнут предел постоянных аккаунтов"
        }
    }

    private fun List<Account>.replace(account: Account) = map { if (account.id == it.id) account else it }

    fun pin(account: Account) {
        val changed = account.withMetadata(pinned = !account.pinned)
        work("Не удалось изменить закрепление", { vault.rename(changed) }, { permanent = permanent.replace(changed) })
    }

    fun remove(account: Account, isTemporary: Boolean) {
        if (busy) return
        if (isTemporary) {
            temporary = temporary.filterNot { account.id == it.id }
            account.key.fill(0)
        } else work("Не удалось удалить аккаунт", { vault.remove(account) }, {
            permanent = permanent.filterNot { account.id == it.id }
            account.key.fill(0)
        })
    }

    fun showBackup() {
        if (busy) return
        resetPanel(Panel.BACKUP)
    }

    fun pickerFailed() {
        pickingImport = false
        message = "На устройстве недоступен выбор файлов"
    }

    fun beginExport() {
        if (loaded && permanent.isNotEmpty() && !busy) {
            panel = Panel.EXPORT
            message = ""
        }
    }

    fun prepareExport(password: String, confirm: String): Boolean {
        if (busy || panel != Panel.EXPORT) return false
        if (password.length !in 8..256) {
            message = "Пароль должен содержать от 8 до 256 символов"
            return false
        }
        if (password != confirm) {
            message = "Пароли не совпадают"
            return false
        }
        exportPassword?.fill('\u0000')
        exportPassword = password.toCharArray()
        resetPanel(Panel.EXPORT_PROGRESS)
        return true
    }

    fun finishExport(uri: Uri?) {
        val password = exportPassword ?: return
        exportPassword = null
        if (uri == null) {
            password.fill('\u0000')
            resetPanel(Panel.BACKUP)
            return
        }
        val accounts = permanent
        work("Не удалось экспортировать файл. Проверьте доступ и свободное место.", {
            try {
                val out = app.contentResolver.openOutputStream(uri, "wt") ?: error("File unavailable")
                out.use { Backup.write(it, accounts, password) }
            } finally { password.fill('\u0000') }
        }, {
            resetPanel()
            tell("Резервная копия сохранена")
        })
    }

    fun prepareImport(): Boolean {
        if (!loaded || busy || pickingImport || panel != Panel.BACKUP) return false
        pickingImport = true
        message = ""
        return true
    }

    fun openImport(uri: Uri?) {
        if (!pickingImport) return
        pickingImport = false
        if (uri == null || !loaded || busy) return
        importUri = uri
        panel = Panel.IMPORT
        message = ""
    }

    fun readImport(password: String) {
        val uri = importUri ?: return
        if (busy) return
        if (password.length !in 1..256) {
            message = "Введите пароль резервной копии"
            return
        }
        val chars = password.toCharArray()
        val known = permanent
        work("", {
            try {
                val source = app.contentResolver.openInputStream(uri) ?: error("File unavailable")
                val incoming = source.use { Backup.read(it, chars) }
                try {
                    compareImport(known, incoming).also { result ->
                        val ids = result.additions.mapTo(HashSet()) { it.id }
                        incoming.filterNot { it.id in ids }.forEach { it.key.fill(0) }
                    }
                } catch (e: Exception) {
                    incoming.forEach { it.key.fill(0) }
                    throw e
                }
            } finally { chars.fill('\u0000') }
        }, {
            importUri = null
            preview = it
            panel = Panel.PREVIEW
        }, { e ->
            message = if (e is AEADBadTagException) "Неверный пароль или повреждённый файл"
                      else "Файл не читается, повреждён или имеет неподдерживаемый формат"
        })
    }

    fun confirmImport() {
        val additions = preview?.additions ?: return
        val empty = permanent.isEmpty()
        if (additions.isEmpty()) { resetPanel(); return }
        work("Не удалось импортировать аккаунты. Попробуйте ещё раз.", { vault.add(additions, empty) }, {
            permanent = permanent + additions
            preview = null
            resetPanel()
            tell("Добавлено аккаунтов: ${additions.size}")
        })
    }

    fun dismiss() {
        if (!busy) resetPanel()
    }

    private fun resetPanel(next: Panel = Panel.NONE) {
        draft?.forget()
        draft = null
        preview?.additions?.forEach { it.key.fill(0) }
        preview = null
        importUri = null
        pickingImport = false
        panel = next
        message = ""
    }

    fun endSession() {
        resetPanel()
        temporary.forEach { it.key.fill(0) }
        temporary = emptyList()
        exportPassword?.fill('\u0000')
        exportPassword = null
    }

    override fun onCleared() {
        endSession()
        permanent.forEach { it.key.fill(0) }
    }
}
