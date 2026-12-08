package org.readaloud.app.di

import javax.inject.Qualifier

/**
 * Marks the application-lifetime [kotlinx.coroutines.CoroutineScope] (review
 * remediation plan F2.5): teardown work such as the exit position save and
 * the session-holder clear runs here, outliving any service, screen or test
 * component.
 */
@Qualifier
annotation class ApplicationScope
