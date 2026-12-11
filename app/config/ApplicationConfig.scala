/*
 * Copyright 2026 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package config

import com.google.inject.Inject
import play.api.i18n.Lang
import uk.gov.hmrc.play.bootstrap.config.ServicesConfig
import utils.FeatureDate

import java.time.LocalDate
import javax.inject.Singleton
import scala.concurrent.duration.*
import scala.util.matching.Regex

@Singleton
class ApplicationConfig @Inject() (config: ServicesConfig) {

  lazy val appName: String = config.getString("appName")

  lazy val ersUrl: String       = config.baseUrl("ers-returns")
  lazy val validatorUrl: String = config.baseUrl("ers-file-validator")

  lazy val upscanProtocol: String     = config.getConfString("upscan.protocol", "http").toLowerCase()
  lazy val upscanInitiateHost: String = config.baseUrl("upscan")
  lazy val upscanRedirectBase: String = config.getString("microservice.services.upscan.redirect-base")

  lazy val urBannerLink: String = config.getString("urBanner.link")
  lazy val ggSignInUrl: String  = config.getString("government-gateway-sign-in.host")

  lazy val enableRetrieveSubmissionData: Boolean = config.getBoolean("settings.enable-retrieve-submission-data")
  lazy val languageTranslationEnabled: Boolean   = config.getConfBool("features.welsh-translation", defBool = true)
  lazy val csopV5Enabled: Boolean                = config.getConfBool("features.csop-v5.enabled", defBool = false)

  lazy val odsSuccessRetryAmount: Int       = config.getInt("retry.ods-success-cache.complete-upload.amount")
  lazy val odsValidationRetryAmount: Int    = config.getInt("retry.ods-success-cache.validation.amount")
  lazy val allCsvFilesCacheRetryAmount: Int = config.getInt("retry.csv-success-cache.all-files-complete.amount")
  lazy val retryDelay: FiniteDuration       = FiniteDuration(config.getString("retry.delay").toInt, "ms")
  lazy val accessThreshold: Int             = config.getInt("accessThreshold")
  lazy val timeOutSeconds: Int              = config.getInt("sessionTimeout.timeoutSeconds")
  lazy val timeOutCountDownSeconds: Int     = config.getInt("sessionTimeout.time-out-countdown-seconds")
  lazy val timeOut: String                  = s"$loginCallback/signed-out"

  lazy val sentViaSchedulerNoOfRowsLimit: Int = config.getInt("sent-via-scheduler-no-of-rows-limit")

  // Previous ExternalUrls Object
  lazy val basGatewayHost: String = config.getString(s"microservice.services.auth.bas-gateway.host")

  lazy val signOutCallback: String =
    s"${config.getString(s"microservice.services.feedback-survey-frontend.url")}?useServiceNavigation"

  lazy val signOut: String              = s"$basGatewayHost/gg/sign-out?continue=$signOutCallback"
  lazy val loginCallback: String        = config.getString(s"microservice.services.auth.login-callback.url")
  lazy val portalDomain: String         = config.getString("portal.domain")
  lazy val hmacToken: String            = config.getString("hmac.hmac_token")
  lazy val hmacOnSwitch: Boolean        = config.getBoolean("hmac.hmac_switch")
  lazy val dassGatewayHost: String      = config.getString("govuk-tax.dass-gateway.host")
  lazy val dassGatewayAgentPath: String = config.getString("govuk-tax.dass-gateway.agent-path")
  lazy val dassGatewayOrgLink: String   = s"$dassGatewayHost/ers/org"
  lazy val dassGatewayOrgPath: String   = config.getString("govuk-tax.dass-gateway.org-path")

  lazy val ampersandRegex: Regex = "(?!&amp;)(?:&)".r

  lazy val userSessionsTTL: Duration = config.getDuration("mongodb.userSessionsCacheTTL")

  lazy val languageMap: Map[String, Lang] = Map(
    "english" -> Lang("en"),
    "cymraeg" -> Lang("cy")
  )

  lazy val uploadFileSizeLimit: Int   = config.getInt("file-size.uploadSizeLimit")
  lazy val uploadFileSizeInMB: Double = uploadFileSizeLimit / 1000 / 1000.toDouble

  lazy val notificationBannerEnabled: Boolean =
    config.getBoolean("microservice.services.features.notification-banner.enabled")

  lazy val notificationBannerPreAprilEnabled: Boolean =
    config.getBoolean("microservice.services.features.notification-banner.pre-april-enabled")

  protected def featureDate: FeatureDate = FeatureDate()

  private def isEnabledFrom(date: LocalDate): Boolean =
    featureDate.isEnabledFrom(date)

  def useV6andV7SchemeEnabledFrom: Boolean = isEnabledFrom(
    LocalDate.parse(config.getString("microservice.services.features.dates.use-V6-and-V7-enabled-from"))
  )

  val confirmationPageRateLimitTTLDuration: FiniteDuration =
    FiniteDuration(config.getInt("confirmation-page-get.maxTps"), "s")

}
