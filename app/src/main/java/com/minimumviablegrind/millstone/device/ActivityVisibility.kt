package com.minimumviablegrind.millstone.device

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class ActivityVisibility : Application.ActivityLifecycleCallbacks {
    private val activities = mutableSetOf<Activity>()
    private val mutableVisible = MutableStateFlow(false)
    val visible = mutableVisible.asStateFlow()

    override fun onActivityStarted(activity: Activity) {
        activities += activity
        mutableVisible.value = true
    }

    override fun onActivityStopped(activity: Activity) {
        activities -= activity
        mutableVisible.value = activities.isNotEmpty()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = onActivityStopped(activity)
}
