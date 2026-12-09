package app.gripbridge

import android.app.Instrumentation
import android.os.Bundle
import org.junit.runner.JUnitCore

/** Checks use synthetic media and camera fixtures. */
class NativeChecks:Instrumentation() {
    internal var exportResumeProbe: String? = null
        private set
    internal var exportResumeImportId: String? = null
        private set
    private var casioButtonProbe = false
    private var casioFindProbe = false
    private var casioHandsFreeProbe = false
    private var gallerySeekProbe = false
    private var androidMediaCommandProbe = false
    private var gamepadMediaProbe = false
    private var mappingSoundProbe = false
    private var rideRoutineTimestampProbe = false
    internal var bleInspectorProbe: String? = null
        private set
    internal var cameraderieHandoffProbe: String? = null
        private set
    private var primaryNavigationProbe = false
    private var desktopLinkCleanupProbe = false
    private var sonyRoutineProbe = false
    private var wifiCameraControlsProbe = false
    private var djiControlProbe = false
    private var djiDiscoveryPermissionProbe = false
    private var discoveryAccessProbe = false
    private var gadgetbridgeRefreshProbe = false
    private var appShortcutProbe = false
    internal var obsRoutinePort: Int? = null
        private set
    internal var visibleControlsPort: Int? = null
        private set
    internal var wakeRoutinePort: Int? = null
        private set
    internal var galleryRenderedSeek = false
        private set
    internal var casioButtonCount = 1
        private set
    override fun onCreate(arguments:Bundle?) {
        super.onCreate(arguments)
        instance=this
        exportResumeProbe = arguments?.getString("exportResumeProbe")?.takeUnless { it == "false" }
        exportResumeImportId = arguments?.getString("exportResumeImportId")
        casioButtonProbe = arguments?.getString("casioButtonProbe") == "true"
        casioFindProbe = arguments?.getString("casioFindProbe") == "true"
        casioHandsFreeProbe = arguments?.getString("casioHandsFreeProbe") == "true"
        galleryRenderedSeek = arguments?.getString("gallerySeekProbe") == "render"
        gallerySeekProbe = galleryRenderedSeek || arguments?.getString("gallerySeekProbe") == "true"
        androidMediaCommandProbe = arguments?.getString("androidMediaCommandProbe") == "true"
        gamepadMediaProbe = arguments?.getString("gamepadMediaProbe") == "true"
        mappingSoundProbe = arguments?.getString("mappingSoundProbe") == "true"
        rideRoutineTimestampProbe = arguments?.getString("rideRoutineTimestampProbe") == "true"
        bleInspectorProbe = arguments?.getString("bleInspectorProbe")
        cameraderieHandoffProbe = arguments?.getString("cameraderieHandoffProbe")
        primaryNavigationProbe = arguments?.getString("primaryNavigationProbe") == "true"
        desktopLinkCleanupProbe = arguments?.getString("desktopLinkCleanupProbe") == "true"
        sonyRoutineProbe = arguments?.getString("sonyRoutineProbe") == "true"
        wifiCameraControlsProbe = arguments?.getString("wifiCameraControlsProbe") == "true"
        djiControlProbe = arguments?.getString("djiControlProbe") == "true"
        djiDiscoveryPermissionProbe = arguments?.getString("djiDiscoveryPermissionProbe") == "true"
        discoveryAccessProbe = arguments?.getString("discoveryAccessProbe") == "true"
        gadgetbridgeRefreshProbe = arguments?.getString("gadgetbridgeRefreshProbe") == "true"
        appShortcutProbe = arguments?.getString("appShortcutProbe") == "true"
        obsRoutinePort = arguments?.getString("obsRoutinePort")?.toIntOrNull()?.takeIf { it in 1..65535 }
        visibleControlsPort = arguments?.getString("visibleControlsPort")?.toIntOrNull()?.takeIf { it in 1..65535 }
        wakeRoutinePort = arguments?.getString("wakeRoutinePort")?.toIntOrNull()?.takeIf { it in 1..65535 }
        casioButtonCount = arguments?.getString("casioButtonCount")?.toIntOrNull()?.coerceIn(1, 3) ?: 1
        start()
    }
    @Volatile var importedImagesFactory:(()->android.app.Activity)?=null
    override fun newActivity(cl:ClassLoader,className:String,intent:android.content.Intent):android.app.Activity {
        if(className==app.gripbridge.gallery.media.history.ImportedImagesActivity::class.java.name)importedImagesFactory?.let { return it() }
        return super.newActivity(cl,className,intent)
    }
    override fun onStart() {
        val result=if (casioButtonProbe) {
            JUnitCore.runClasses(app.gripbridge.remote.CasioButtonProbe::class.java)
        } else if (casioFindProbe) {
            JUnitCore.runClasses(app.gripbridge.remote.CasioFindProbe::class.java)
        } else if (casioHandsFreeProbe) {
            JUnitCore.runClasses(app.gripbridge.remote.HandsFreePhoneProbe::class.java)
        } else if (gallerySeekProbe) {
            JUnitCore.runClasses(app.gripbridge.gallery.media.GallerySeekProbe::class.java)
        } else if (androidMediaCommandProbe) {
            JUnitCore.runClasses(app.gripbridge.remote.AndroidMediaCommandProbe::class.java)
        } else if (gamepadMediaProbe) {
            JUnitCore.runClasses(app.gripbridge.remote.GamepadMediaProbe::class.java)
        } else if (desktopLinkCleanupProbe) {
            JUnitCore.runClasses(app.gripbridge.remote.DesktopLinkCleanupProbe::class.java)
        } else if (djiControlProbe) {
            JUnitCore.runClasses(DjiControlAssignmentProbe::class.java)
        } else if (discoveryAccessProbe) {
            JUnitCore.runClasses(DiscoveryAccessProbe::class.java)
        } else if (djiDiscoveryPermissionProbe) {
            JUnitCore.runClasses(DjiDiscoveryPermissionProbe::class.java)
        } else if (wifiCameraControlsProbe) {
            JUnitCore.runClasses(WifiCameraControlsProbe::class.java)
        } else if (sonyRoutineProbe) {
            JUnitCore.runClasses(app.gripbridge.sony.SonyRoutineProbe::class.java)
        } else if (gadgetbridgeRefreshProbe) {
            JUnitCore.runClasses(app.gripbridge.remote.GadgetbridgeRefreshProbe::class.java)
        } else if (appShortcutProbe) {
            JUnitCore.runClasses(app.gripbridge.remote.AppShortcutProbe::class.java)
        } else if (bleInspectorProbe != null) {
            JUnitCore.runClasses(BleInspectorProbe::class.java)
        } else if (cameraderieHandoffProbe != null) {
            JUnitCore.runClasses(CameraderieHandoffProbe::class.java)
        } else if (primaryNavigationProbe) {
            JUnitCore.runClasses(PrimaryNavigationProbe::class.java)
        } else if (rideRoutineTimestampProbe) {
            JUnitCore.runClasses(app.gripbridge.sessions.RideRoutineTimestampProbe::class.java)
        } else if (mappingSoundProbe) {
            JUnitCore.runClasses(app.gripbridge.remote.MappingSoundProbe::class.java)
        } else if (wakeRoutinePort != null) {
            JUnitCore.runClasses(app.gripbridge.remote.WakeRoutineProbe::class.java)
        } else if (visibleControlsPort != null) {
            JUnitCore.runClasses(app.gripbridge.remote.VisibleControlsProbe::class.java)
        } else if (obsRoutinePort != null) {
            JUnitCore.runClasses(app.gripbridge.remote.ObsRoutineProbe::class.java)
        } else if (exportResumeProbe != null) {
            JUnitCore.runClasses(app.gripbridge.gallery.media.edit.ExportResumeProbe::class.java)
        } else JUnitCore.runClasses(app.gripbridge.sony.SonyMediaNativeTest::class.java,
            app.gripbridge.gallery.media.GalleryQueueJournalTest::class.java,
            app.gripbridge.gallery.media.GalleryQueueNotificationTest::class.java,
            app.gripbridge.gallery.media.edit.Main10LutNativeTest::class.java,
            app.gripbridge.remote.ObsNetworkPolicyTest::class.java,
            app.gripbridge.remote.SavedCameraBookmarksTest::class.java,
            app.gripbridge.insta360.X4OperationProbe::class.java)
        val report=Bundle().apply {
            putInt("tests",result.runCount);putInt("failures",result.failureCount)
            casioButtonResult?.let { putString("casio_button", it) }
            putString("stream",if(result.wasSuccessful()) "Native media checks passed" else result.failures.joinToString("\n") {
                val location=it.exception.stackTrace.firstOrNull { frame -> frame.className.startsWith("app.gripbridge") }
                "${it.testHeader}: ${it.exception.javaClass.simpleName}: ${it.exception.message.orEmpty().take(500)} @ ${location?.className}:${location?.lineNumber}"
            })
        }
        finish(if(result.wasSuccessful()) android.app.Activity.RESULT_OK else android.app.Activity.RESULT_CANCELED,report)
    }
    internal var casioButtonResult: String? = null
    companion object { lateinit var instance:NativeChecks }
}
