package dev.desx.widget

import android.appwidget.AppWidgetManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetActionReceiverTest {

    @Test
    fun acceptsOnlyFiveWidgetToggleActions() {
        assertTrue(WidgetActionReceiver.isAllowedAction(DeckActionsWidgetProvider.ACTION_TOGGLE_SCREEN_SHARE))
        assertTrue(WidgetActionReceiver.isAllowedAction(DeckActionsWidgetProvider.ACTION_TOGGLE_ADB))
        assertTrue(WidgetActionReceiver.isAllowedAction(DeckActionsWidgetProvider.ACTION_TOGGLE_MIC))
        assertTrue(WidgetActionReceiver.isAllowedAction(DeckActionsWidgetProvider.ACTION_TOGGLE_RECORD))
        assertTrue(WidgetActionReceiver.isAllowedAction(DeckActionsWidgetProvider.ACTION_TOGGLE_CAMERA))
    }

    @Test
    fun rejectsNullEmptyLifecycleAndUnknownActions() {
        assertFalse(WidgetActionReceiver.isAllowedAction(null))
        assertFalse(WidgetActionReceiver.isAllowedAction(""))
        assertFalse(WidgetActionReceiver.isAllowedAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE))
        assertFalse(WidgetActionReceiver.isAllowedAction("dev.desx.widget.TOGGLE_UNKNOWN"))
        assertFalse(WidgetActionReceiver.isAllowedAction("android.intent.action.MAIN"))
    }
}
