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

package controllers

import _root_.models.*
import config.ApplicationConfig
import connectors.ErsConnector
import controllers.auth.{AuthAction, RequestWithOptionalAuthContext}
import models.upscan.{Failed, UploadStatus, UploadedSuccessfully}
import org.apache.pekko.actor.ActorSystem
import play.api.Logging
import play.api.i18n.{I18nSupport, Messages}
import play.api.mvc.*
import services.{FrontendSessionService, UpscanService}
import uk.gov.hmrc.http.{HeaderCarrier, HttpResponse}
import uk.gov.hmrc.play.bootstrap.frontend.controller.FrontendController
import utils.*

import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Try

@Singleton
class FileUploadController @Inject() (
  val mcc: MessagesControllerComponents,
  val ersConnector: ErsConnector,
  val sessionService: FrontendSessionService,
  val upscanService: UpscanService,
  globalErrorView: views.html.global_error,
  fileUploadErrorsView: views.html.file_upload_errors,
  fileUploadErrorsOdsView: views.html.file_upload_errors_ods,
  fileUploadErrorsIncorrectTemplateView: views.html.file_upload_errors_incorrect_template,
  fileSizeLimitErrorView: views.html.file_size_limit_error,
  templateFailureView: views.html.template_version_problem,
  upscanOdsFileUploadView: views.html.upscan_ods_file_upload,
  fileUploadProblemView: views.html.file_upload_problem,
  invalidMimeErrorView: views.html.invalid_mime_error,
  authAction: AuthAction
)(using
  val ec: ExecutionContext,
  val ersUtil: ERSUtil,
  val appConfig: ApplicationConfig,
  val actorSystem: ActorSystem
) extends FrontendController(mcc) with I18nSupport with Retryable with Logging {

  def uploadFilePage(): Action[AnyContent] = authAction.async { implicit request =>
    (for {
      requestObject <- sessionService.fetch[RequestObject](ersUtil.ERS_REQUEST_OBJECT)
      response      <- upscanService.getUpscanFormDataOds(requestObject.getSchemeReference)
      _             <- ersConnector.createCallbackRecord
    } yield Ok(upscanOdsFileUploadView(requestObject, response))) recover { case e: Throwable =>
      logger.error(
        s"[FileUploadController][uploadFilePage] failed with exception ${e.getMessage}, timestamp: ${System.currentTimeMillis()}.",
        e
      )
      getGlobalErrorPage
    }
  }

  def success(): Action[AnyContent] = authAction.async { implicit request =>
    val futureCallbackData: Future[Option[UploadStatus]] =
      (() => ersConnector.getCallbackRecord).withRetry(appConfig.odsSuccessRetryAmount, callingFunc = "success") { opt =>
        opt.fold(true) {
          case _: UploadedSuccessfully | Failed => true
          case _                                => false
        }
      }

    (for {
      file <- futureCallbackData
    } yield file match {
      case Some(file: UploadedSuccessfully) =>
        val fileName = file.name.toLowerCase

        if (FileNameHelper.isIncorrectFileName(fileName)) {
          logger.info(
            "[FileUploadController][success] User uploaded a file with a name that failed the non-JS filename checks"
          )
          Future(getFileUploadProblemPage())
        } else if (!MimeTypeValidator.checkIsODSMimeType(file.mimeType)) {
          logger.error(
            s"[FileUploadController][success] Validation failed due to wrong mime type"
          )

          for {
            requestObject   <- sessionService.fetch[RequestObject](ersUtil.ERS_REQUEST_OBJECT)
            sessionFileType <- sessionService.fetch[CheckFileType](ersUtil.FILE_TYPE_CACHE)
          } yield {
            val fileType = sessionFileType.checkFileType.getOrElse("Not Found")
            UnsupportedMediaType(
              invalidMimeErrorView(
                requestObject,
                List(fileName),
                fileType.toUpperCase
              )
            )
          }
        } else if (fileName.endsWith(".csv")) {
          logger.info("[FileUploadController][success] User uploaded a csv file instead of an ods file")
          Future(getFileUploadProblemPage())
        } else if (!fileName.endsWith(".ods")) {
          logger.info("[FileUploadController][success] User uploaded a non ods file")
          Future(getFileUploadProblemPage())
        } else {
          sessionService.cache[String](ersUtil.FILE_NAME_CACHE, file.name).map { _ =>
            Redirect(routes.FileUploadController.validationResults())
          }
        }
      case Some(Failed)                     =>
        logger.warn("[FileUploadController][success] Upload status is failed")
        Future.successful(getGlobalErrorPage)
      case None                             =>
        logger.warn(s"[FileUploadController][success] Failed to verify upload. No data found in cache")
        throw new Exception("Upload data missing in cache for ODS file.")
    }).flatMap(identity) recover {
      case e: LoopException[Option[UploadStatus] @unchecked] =>
        logger.error(
          s"[FileUploadController][success] Failed to verify upload. Upload status: ${e.finalFutureData.flatten}",
          e
        )
        getGlobalErrorPage
      case e: Exception                                      =>
        logger.error(s"[FileUploadController][success] failed to save ods file with exception ${e.getMessage}.", e)
        getGlobalErrorPage
    }
  }

  def validationResults(): Action[AnyContent] = authAction.async { implicit request =>
    val futureCallbackData =
      (() => ersConnector.getCallbackRecord)
        .withRetry(appConfig.odsValidationRetryAmount, callingFunc = "validationResults")(
          _.exists(_.isInstanceOf[UploadedSuccessfully])
        )

    (for {
      all                <- sessionService.fetch[ErsMetaData](ersUtil.ERS_METADATA)
      connectorResponse  <- ersConnector.removePresubmissionData(all.schemeInfo)
      callbackData       <- futureCallbackData
      validationResponse <-
        if (connectorResponse.status == OK) {
          handleValidationResponse(callbackData.get.asInstanceOf[UploadedSuccessfully], all.schemeInfo)
        } else {
          logger.error(
            s"[FileUploadController][validationResults] removePresubmissionData failed with status ${connectorResponse.status}, " +
              s"timestamp: ${System.currentTimeMillis()}."
          )
          Future.successful(getGlobalErrorPage)
        }
    } yield validationResponse) recover {
      case e: LoopException[Option[UploadStatus] @unchecked] =>
        logger.error(
          s"[FileUploadController][validationResults] Failed to validate as file is not yet successfully uploaded. Current cache data: ${e.finalFutureData.flatten}",
          e
        )
        getGlobalErrorPage
      case e: Throwable                                      =>
        logger.error(
          s"[FileUploadController][validationResults] validationResults failed with Exception ${e.getMessage}",
          e
        )
        getGlobalErrorPage
    }
  }

  def handleValidationResponse(callbackData: UploadedSuccessfully, schemeInfo: SchemeInfo)(using
    request: RequestWithOptionalAuthContext[AnyContent],
    hc: HeaderCarrier
  ): Future[Result] = {
    val schemeRef = schemeInfo.schemeRef
    ersConnector.validateFileData(callbackData, schemeInfo).map { res =>
      logger.info(
        s"[FileUploadController][handleValidationResponse] Response from validator: ${res.status}, timestamp: ${System.currentTimeMillis()}."
      )
      res.status match {
        case OK =>
          logger.info(
            s"[FileUploadController][handleValidationResponse] Validation is successful for schemeRef: $schemeRef, timestamp: ${System.currentTimeMillis()}."
          )
          sessionService.cache(ersUtil.VALIDATED_SHEETS, res.body)
          Redirect(controllers.schemeOrganiser.routes.SchemeOrganiserBasedInUkController.questionPage())

        case BAD_REQUEST if res.body.contains("Incorrect ERS Template") =>
          handleIncorrectErsTemplate(res, schemeInfo)

        case BAD_REQUEST =>
          logger.warn(
            s"[FileUploadController][handleValidationResponse] Validation is not successful for schemeRef: $schemeRef, timestamp: ${System.currentTimeMillis()}."
          )
          Redirect(routes.FileUploadController.validationFailure())

        case _ =>
          logger.error(
            s"[FileUploadController][handleValidationResponse] Validate file data failed with Status ${res.status}, timestamp: ${System.currentTimeMillis()}."
          )
          getGlobalErrorPage
      }
    }
  }

  private def handleIncorrectErsTemplate(response: HttpResponse, schemeInfo: SchemeInfo)(using
    request: RequestWithOptionalAuthContext[AnyContent]
  ): Result =
    println("response" + response.body)
    Try(response.json.as[SchemeMismatchError]).toOption match {
      case Some(schemeMismatchError) =>
        logger.warn(
          s"[FileUploadController][handleIncorrectErsTemplate] The request scheme type does not match the expected scheme type for schemeRef:" +
            s" ${schemeInfo.schemeRef}, timestamp: ${System.currentTimeMillis()}."
        )

        Redirect(routes.FileUploadController.odsSchemeMismatchFailure()).withSession(
          request.session +
            ("expectedScheme" -> schemeMismatchError.expectedSchemeType.toUpperCase) +
            ("requestScheme"  -> schemeMismatchError.requestSchemeType.toUpperCase)
        )

      case None if schemeInfo.schemeType == "CSOP" =>
        logger.warn(
          s"[FileUploadController][handleIncorrectErsTemplate] Validation is not successful for schemeRef:" +
            s" ${schemeInfo.schemeRef}, timestamp: ${System.currentTimeMillis()}. Wrong CSOP template used for tax year."
        )

        Redirect(routes.FileUploadController.templateFailure())

      case None if response.body.contains("Incorrect ERS Template - Sheet Name isn't as expected") =>
        logger.warn(
          s"[FileUploadController][handleIncorrectErsTemplate] Validation is not successful for schemeRef: " +
            s"${schemeInfo.schemeRef}, timestamp: ${System.currentTimeMillis()} due to Incorrect ERS Template - Sheet Name isn't as expected"
        )

        Redirect(routes.FileUploadController.inCorrectERSTemplate())

      case None =>
        Redirect(routes.FileUploadController.validationFailure())
    }

  def validationFailure(): Action[AnyContent] = authAction.async { implicit request =>
    logger.info("[FileUploadController][validationFailure] Validation Failure: " + (System.currentTimeMillis() / 1000))
    (for {
      requestObject <- sessionService.fetch[RequestObject](ersUtil.ERS_REQUEST_OBJECT)
      fileType      <- sessionService.fetch[CheckFileType](ersUtil.FILE_TYPE_CACHE)
    } yield Ok(fileUploadErrorsView(requestObject, fileType.checkFileType.getOrElse("")))) recover {
      case e: Throwable =>
        logger.error(
          s"[FileUploadController][validationFailure] failed with Exception ${e.getMessage}, timestamp: ${System.currentTimeMillis()}.",
          e
        )
        getGlobalErrorPage
    }
  }

  def inCorrectERSTemplate(): Action[AnyContent] = authAction.async { implicit request =>
    logger.info(
      "[FileUploadController][inCorrectERSTemplate] Incorrect ERS Template - Sheet Name isn't as expected, timestamp: " + (System
        .currentTimeMillis() / 1000)
    )
    (for {
      requestObject <- sessionService.fetch[RequestObject](ersUtil.ERS_REQUEST_OBJECT)
      fileType      <- sessionService.fetch[CheckFileType](ersUtil.FILE_TYPE_CACHE)
    } yield Ok(fileUploadErrorsIncorrectTemplateView(requestObject, fileType.checkFileType.getOrElse("")))) recover {
      case e: Throwable =>
        logger.error(
          s"[FileUploadController][inCorrectERSTemplate] failed with Exception ${e.getMessage}, timestamp: ${System.currentTimeMillis()}.",
          e
        )
        getGlobalErrorPage
    }
  }

  def odsSchemeMismatchFailure(): Action[AnyContent] = authAction.async { implicit request =>
    logger.info(
      "[FileUploadController][odsSchemeMismatchFailure] Scheme Mismatch Failure: " + (System.currentTimeMillis() / 1000)
    )
    (for {
      requestObject <- sessionService.fetch[RequestObject](ersUtil.ERS_REQUEST_OBJECT)
    } yield (request.session.get("expectedScheme"), request.session.get("requestScheme")) match {
      case (Some(expectedScheme), Some(requestScheme)) =>
        val schemeUrl: String = request.authData.getDassPortalLink(appConfig)
        Ok(fileUploadErrorsOdsView(requestObject, schemeUrl, expectedScheme, requestScheme))
      case _                                           =>
        logger.warn("[odsSchemeMismatchFailure] Missing expected/request scheme in flash scope")
        getGlobalErrorPage
    }) recover { case e: Throwable =>
      logger.error(
        s"[FileUploadController][odsSchemeMismatchFailure] failed with Exception ${e.getMessage}, timestamp: ${System.currentTimeMillis()}.",
        e
      )
      getGlobalErrorPage
    }
  }

  def templateFailure(): Action[AnyContent] = authAction.async { implicit request =>
    logger.info("[FileUploadController][templateFailure] Template Failure: " + (System.currentTimeMillis() / 1000))
    (for {
      requestObject <- sessionService.fetch[RequestObject](ersUtil.ERS_REQUEST_OBJECT)
    } yield Ok(
      templateFailureView(
        requestObject,
        DateUtils.getFullTaxYear(requestObject.taxYear.getOrElse("")),
        csopV5required(requestObject)
      )
    )) recover { case e: Throwable =>
      logger.error(
        s"[FileUploadController][templateFailure] failed with Exception ${e.getMessage}, timestamp: ${System.currentTimeMillis()}.",
        e
      )
      getGlobalErrorPage
    }
  }

  def failure(): Action[AnyContent] = authAction.async { implicit request =>
    val errorCode      = request.getQueryString("errorCode").getOrElse("Unknown")
    val errorMessage   = request.getQueryString("errorMessage").getOrElse("Unknown")
    val errorRequestId = request.getQueryString("errorRequestId").getOrElse("Unknown")

    logger.error(s"Upscan Failure. errorCode: $errorCode, errorMessage: $errorMessage, errorRequestId: $errorRequestId")

    if (errorCode == "EntityTooLarge") {
      val backLinkUrl = routes.FileUploadController.uploadFilePage().url
      Future.successful(BadRequest(fileSizeLimitErrorView(backLinkUrl)))
    } else {
      Future.successful(getFileUploadProblemPage())
    }
  }

  def getFileUploadProblemPage()(using request: RequestHeader, messages: Messages): Result =
    BadRequest(
      fileUploadProblemView(
        "ers.file_problem.title"
      )(request, messages, appConfig)
    )

  def getGlobalErrorPage(using request: RequestHeader, messages: Messages): Result =
    InternalServerError(
      globalErrorView(
        "ers.global_errors.title",
        "ers.global_errors.heading",
        "ers.global_errors.message"
      )(request, messages, appConfig)
    )

  @throws[IllegalArgumentException]
  private def csopV5required(requestObject: RequestObject): Boolean =
    Try(requestObject.taxYear.getOrElse("2023/24").split("/")(0).toInt >= 2023)
      .getOrElse(
        throw new IllegalArgumentException(
          s"Invalid tax year format or conversion error: ${requestObject.taxYear}, expected format YYYY/YY"
        )
      )

}
