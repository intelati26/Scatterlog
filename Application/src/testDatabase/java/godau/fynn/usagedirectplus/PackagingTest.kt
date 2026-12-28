package godau.fynn.usagedirectplus

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PackagingTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun applicationIdIsInOwnNamespace() {
        assertThat(BuildConfig.APPLICATION_ID).isEqualTo("app.scatterlog.debug")
    }

    /** Without it, nothing that is recorded can be sent anywhere. Covers what libraries add, too. */
    @Test
    fun appCannotAccessTheInternet() {
        val permissions = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.toList()
        assertThat(permissions).contains(android.Manifest.permission.PACKAGE_USAGE_STATS)
        assertThat(permissions).doesNotContain(android.Manifest.permission.INTERNET)
    }

    @Test
    fun noAccessibilityServiceIsDeclared() {
        val services = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_SERVICES)
            .services
            .orEmpty()

        assertThat(services.map { it.name }).isNotEmpty()
        assertThat(services.filter { it.permission == android.Manifest.permission.BIND_ACCESSIBILITY_SERVICE })
            .isEmpty()
    }

    @Test
    fun feedbackOpensIssueTrackerInsteadOfUpstreamEmail() {
        assertThat(context.getString(R.string.url_feedback))
            .isEqualTo("https://github.com/intelati26/scatterlog/issues")
    }
}
