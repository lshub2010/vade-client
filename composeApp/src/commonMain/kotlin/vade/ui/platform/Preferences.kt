package vade.ui.platform

/**
 * 三端键值存储的窄接口。
 *
 * 三端各一个 [platformPreferenceStore] actual：桌面写用户级偏好节点、Android 写应用私有
 * SharedPreferences、Web 写 localStorage。三端只回答「某个键的字符串值」，**不认识**任何
 * 业务概念——键名与编解码由调用方集中持有（草稿在 `chat/DraftStore`、通知开关在
 * `pages/profile/NotificationPrefs`、管理面地址与凭据在 `admin/` 下各文件），三端不可能各自漂移
 * （这正是 `data/SourceConfig.kt` 对「一次解析、三端共享」的同一纪律）。
 *
 * 存储层不承诺成功：读失败 / 写失败一律按「没有存过 / 没存上」处理。偏好丢了最多回到
 * 出厂默认，不该让启动路径崩掉——所以 [Preferences] 里那两处 `runCatching` 是刻意的，
 * 不是偷懒。写入失败也不会回滚界面状态：用户这一轮的选择照样生效，只是下次启动不记得。
 */
interface PreferenceStore {

    /** 该键当前的值；没存过 = null。 */
    fun read(key: String): String?

    /** 写入该键；传 null = 删除。 */
    fun write(key: String, value: String?)
}

/** 平台存储。由各端 actual 提供，commonMain 只认这个接口。 */
expect fun platformPreferenceStore(): PreferenceStore

/**
 * 进程内实现：测试注入用，也是平台存储不可用时的兜底。
 *
 * `snapshot()` 让测试能直接断言「真的写了哪几对键值」，而不是只能读回来猜。
 */
class InMemoryPreferenceStore(initial: Map<String, String> = emptyMap()) : PreferenceStore {
    private val values = initial.toMutableMap()

    fun snapshot(): Map<String, String> = values.toMap()

    override fun read(key: String): String? = values[key]

    override fun write(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }
}

/**
 * 当前生效的存储。生产 = [platformPreferenceStore]；测试在组合屏幕之前换成
 * [InMemoryPreferenceStore]，免得把断言写进开发机的真实偏好文件里。
 */
object Preferences {

    var store: PreferenceStore = platformPreferenceStore()
        internal set

    fun read(key: String): String? = runCatching { store.read(key) }.getOrNull()

    fun write(key: String, value: String?) {
        runCatching { store.write(key, value) }
    }
}
