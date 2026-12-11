package app.freebudsfinder

import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.freebudsfinder.cloud.CloudFix
import app.freebudsfinder.cloud.SessionVault
import app.freebudsfinder.screen.HuaweiLoginActivity
import app.freebudsfinder.screen.MapActivity
import app.freebudsfinder.screen.PositionMapView
import app.freebudsfinder.screen.UpdateActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class AppSmokeTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun groupsLocationNearbyAndSettingsWithoutAnAccount() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.window.decorView
                assertTrue(root.hasText("添加已配对耳机"))
                assertFalse(root.descendants().any { it is WebView })
                root.button("附近寻找").performClick()
                assertTrue(root.hasText("读取已配对设备"))
                assertTrue(root.hasText("方向与米级测距"))
                assertFalse(root.button("开始低功耗蓝牙扫描").isEnabled)
                root.button("设置").performClick()
                assertTrue(root.hasText("导入会话"))
                assertTrue(root.hasText("华为账号"))
                assertTrue(root.hasText("Pro 4 账号绑定"))
                root.button("设备位置").performClick()
                assertTrue(root.hasText("添加已配对耳机"))
            }
        }
    }

    @Test fun exposesGitHubUpdates() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity {
                it.window.decorView.button("设置").performClick()
                assertTrue(it.window.decorView.button("检查更新").isEnabled)
            }
        }
        ActivityScenario.launch<UpdateActivity>(Intent(context, UpdateActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.window.decorView
                assertTrue(root.hasText("应用更新"))
                assertTrue(root.hasText("当前版本 ${BuildConfig.VERSION_NAME}"))
                assertTrue(root.button("打开 GitHub Releases").isEnabled)
            }
        }
    }

    @Test fun opensOfficialLoginSurfaceWithSecureWindow() {
        val intent = Intent(context, HuaweiLoginActivity::class.java)
        ActivityScenario.launch<HuaweiLoginActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                val root = activity.window.decorView
                val web = root.descendants().filterIsInstance<WebView>().single()
                assertFalse(web.settings.allowFileAccess)
                assertFalse(web.settings.allowContentAccess)
                assertTrue(root.hasText("完成登录，读取设备"))
                assertTrue(root.hasText("查找设备网页"))
            }
        }
    }

    @Test fun showsCloudPositionWithoutContactingMapBeforeConsent() {
        val publicExample = CloudFix(51.500729, -0.124625, 18.0, Instant.EPOCH, true)
        val intent = MapActivity.intent(context, "充电盒", "上次位置 · 云端误差约 18 米", publicExample)
        ActivityScenario.launch<MapActivity>(intent).use { scenario ->
            scenario.onActivity { activity ->
                val root = activity.window.decorView
                assertTrue(root.hasText("51.500729, -0.124625"))
                assertTrue(root.hasText("上次位置 · 云端误差约 18 米"))
                assertTrue(root.hasText("加载底图"))
                assertFalse(root.descendants().any { it is WebView })
            }
        }
    }

    @Test fun inlineMapDoesNotCreateWebViewUntilAsked() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val map = PositionMapView(activity)
                val sample = CloudFix(51.500729, -0.124625, 18.0, Instant.EPOCH, true)
                map.setActive(true)
                map.bind(sample, "暂无记录")
                assertEquals(View.VISIBLE, map.button("加载位置地图").visibility)
                assertFalse(map.descendants().any { it is WebView })
                map.bind(null, "此部件没有位置")
                assertTrue(map.hasText("此部件没有位置"))
                assertEquals(View.GONE, map.button("加载位置地图").visibility)
                assertFalse(map.descendants().any { it is WebView })
            }
        }
    }

    @Test fun storesSessionEncryptedAndClearsItOnSignOut() {
        // This app-private vault is exercised only on the disposable test emulator.
        val credentials = "JSESSIONID=sample_session; USER_ID=sample_owner; CSRFToken=sample_csrf"
        val vault = SessionVault(context)
        try {
            assertTrue(vault.save(credentials))
            assertEquals(credentials, vault.read())
            val raw = context.getSharedPreferences("huawei_session", Context.MODE_PRIVATE).getString("session", null)
            assertNotNull(raw)
            assertFalse(raw!!.contains("sample_session"))
        } finally {
            vault.clear()
        }
        assertNull(vault.read())
    }

    private fun View.hasText(value: String): Boolean = descendants().filterIsInstance<TextView>().any { it.text.toString() == value }
    private fun View.button(value: String): Button = descendants().filterIsInstance<Button>().first { it.text.toString() == value }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }
}
