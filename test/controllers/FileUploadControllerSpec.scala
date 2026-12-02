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

import controllers.auth.RequestWithOptionalAuthContext
import models.*
import models.upscan.{Failed, UploadedSuccessfully}
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.stream.Materializer
import org.mockito.ArgumentMatchers.{eq as meq, *}
import org.mockito.Mockito.*
import org.scalatest.Assertion
import org.scalatestplus.mockito.MockitoSugar
import org.scalatestplus.play.PlaySpec
import org.scalatestplus.play.guice.GuiceOneAppPerSuite
import play.api.i18n
import play.api.i18n.{MessagesApi, MessagesImpl}
import play.api.libs.json.Json
import play.api.mvc.*
import play.api.mvc.request.RequestTarget
import play.api.test.FakeRequest
import play.api.test.Helpers.*
import services.UpscanService
import uk.gov.hmrc.http.{HeaderCarrier, HttpResponse}
import utils.{ERSFakeApplicationConfig, ErsTestHelper, UpscanData}
import views.html.*

import java.time.Instant
import scala.concurrent.{ExecutionContext, Future}

class FileUploadControllerSpec
    extends PlaySpec
    with MockitoSugar
    with LegacyI18nSupport
    with ERSFakeApplicationConfig
    with UpscanData
    with ErsTestHelper
    with GuiceOneAppPerSuite {

  val mockMCC: MessagesControllerComponents = DefaultMessagesControllerComponents(
    messagesActionBuilder,
    DefaultActionBuilder(stubBodyParser[AnyContent]()),
    cc.parsers,
    fakeApplication().injector.instanceOf[MessagesApi],
    cc.langs,
    cc.fileMimeTypes,
    ExecutionContext.global
  )

  given testMessages: MessagesImpl = MessagesImpl(i18n.Lang("en"), mockMCC.messagesApi)

  val testOptString: Option[String] = Some("test")

  val schemeInfo: SchemeInfo = SchemeInfo(
    testOptString.get,
    Instant.now,
    testOptString.get,
    "2024/25",
    testOptString.get,
    "CSOP"
  )

  val validErsMetaData: ErsMetaData =
    ErsMetaData(schemeInfo, "ipRef", Some("aoRef"), "empRef", Some("agentRef"), Some("sapNumber"))

  val ersRequestObject: RequestObject = RequestObject(
    testOptString,
    Some("2023/24"),
    testOptString,
    Some("CSOP"),
    Some("CSOP"),
    testOptString,
    testOptString,
    testOptString,
    testOptString
  )

  lazy val mockUpscanService: UpscanService                                                   = mock[UpscanService]
  given mockActorSystem: ActorSystem                                                          = app.injector.instanceOf[ActorSystem]
  val globalErrorView: global_error                                                           = app.injector.instanceOf[global_error]
  val fileUploadErrorsView: file_upload_errors                                                = app.injector.instanceOf[file_upload_errors]
  val fileUploadErrorsOdsView: file_upload_errors_ods                                         = app.injector.instanceOf[file_upload_errors_ods]
  val templateFailureView: template_version_problem                                           = app.injector.instanceOf[template_version_problem]
  val fileSizeLimitErrorView: file_size_limit_error                                           = app.injector.instanceOf[file_size_limit_error]
  val upscanOdsFileUploadView: upscan_ods_file_upload                                         = app.injector.instanceOf[upscan_ods_file_upload]
  val fileUploadProblemView: file_upload_problem                                              = app.injector.instanceOf[file_upload_problem]
  val invalidMimeError: views.html.invalid_mime_error                                         = app.injector.instanceOf[invalid_mime_error]

  val fileUploadErrorsIncorrectTemplateView: views.html.file_upload_errors_incorrect_template =
    app.injector.instanceOf[file_upload_errors_incorrect_template]

  given materializer: Materializer = app.materializer

  object TestFileUploadController
      extends FileUploadController(
        mockMCC,
        mockErsConnector,
        mockSessionService,
        mockUpscanService,
        globalErrorView,
        fileUploadErrorsView,
        fileUploadErrorsOdsView,
        fileUploadErrorsIncorrectTemplateView,
        fileSizeLimitErrorView,
        templateFailureView,
        upscanOdsFileUploadView,
        fileUploadProblemView,
        invalidMimeError,
        testAuthAction
      )

  when(mockSessionService.fetch[CheckFileType](refEq("check-file-type"))(using any(), any()))
    .thenReturn(Future.successful(CheckFileType(Some("csv"))))

  def failure(request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest())(handler: Future[Result] => Any): Unit =
    handler(TestFileUploadController.failure().apply(request))

  def validationFailure(request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest())(
    handler: Future[Result] => Any
  ): Unit =
    handler(TestFileUploadController.validationFailure().apply(request))

  def templateFailure(request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest())(
    handler: Future[Result] => Any
  ): Unit =
    handler(TestFileUploadController.templateFailure().apply(request))

  def inCorrectERSTemplate(request: FakeRequest[AnyContentAsEmpty.type] = FakeRequest())(
    handler: Future[Result] => Any
  ): Unit =
    handler(TestFileUploadController.inCorrectERSTemplate().apply(request))

  def checkGlobalErrorPage(result: Future[Result]): Assertion = {
    status(result)        mustBe INTERNAL_SERVER_ERROR
    contentAsString(result) must include(testMessages("ers.global_errors.title"))
  }

  def checkMimeErrorPage(result: Future[Result]): Assertion = {
    status(result)        mustBe UNSUPPORTED_MEDIA_TYPE
    contentAsString(result) must include(testMessages("ers.invalid_mime.heading"))
  }

  def checkFileUploadProblemPage(result: Future[Result]): Assertion = {
    status(result)        mustBe BAD_REQUEST
    contentAsString(result) must include(testMessages("ers.file_problem.heading"))
  }

  "uploadFilePage" must {
    when(mockSessionService.fetch[RequestObject](any())(using any(), any()))
      .thenReturn(Future.successful(ersRequestObject))
    "return OK" when {
      "Upscan form data is successfully returned and callback record is created in session cache" in {
        when(mockUpscanService.getUpscanFormDataOds(anyString())(using any[HeaderCarrier], any[RequestHeader]))
          .thenReturn(Future.successful(upscanInitiateResponse))
        when(mockErsConnector.createCallbackRecord(using any(), any()))
          .thenReturn(Future.successful(CREATED))

        setAuthMocks()
        val result = TestFileUploadController.uploadFilePage()(testFakeRequest)
        status(result) mustBe OK
      }
    }

    "return global error page" when {
      "Upscan service returns an exception retrieving form data" in {
        reset(mockErsConnector)
        setAuthMocks()
        when(mockUpscanService.getUpscanFormDataOds(anyString())(using any[HeaderCarrier], any[RequestHeader]))
          .thenReturn(Future.failed(new Exception("Expected exception")))
        when(mockSessionService.fetch[RequestObject](meq(ERS_REQUEST_OBJECT))(using any(), any()))
          .thenReturn(Future.successful(ersRequestObject))

        val result = TestFileUploadController.uploadFilePage()(testFakeRequest)
        checkGlobalErrorPage(result)

        verify(mockErsConnector, never()).createCallbackRecord(using any(), any())
      }

      "Session service returns an exception creating callback record" in {
        when(mockUpscanService.getUpscanFormDataOds(anyString())(using any[HeaderCarrier], any[RequestHeader]))
          .thenReturn(Future.successful(upscanInitiateResponse))
        when(mockErsConnector.createCallbackRecord(using any(), any()))
          .thenReturn(Future.failed(new Exception("Expected exception")))

        setAuthMocks()
        val result = TestFileUploadController.uploadFilePage()(testFakeRequest)
        checkGlobalErrorPage(result)
      }
    }
  }

  "success" must {
    "return OK" when {
      "Callback record is returned with a successful upload and file name is cached" in {
        // filename contains spaces and all ASCII punctuation not on the deny-list: (! ' ( ) - . ; = _ `),
        // plus non-ASCII: é – (en dash)
        val fileName = "ERS return !'()-;=_`é–.ods"
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfully.copy(name = fileName))))
        when(mockSessionService.cache(meq("file-name"), meq(fileName))(using any(), any()))
          .thenReturn(Future.successful(sessionPair))

        setAuthMocks()

        val result = TestFileUploadController.success()(testFakeRequest)

        status(result)           mustBe SEE_OTHER
        redirectLocation(result) mustBe Some(routes.FileUploadController.validationResults().url)
      }
    }

    "return invalid Mime Error page" when {
      "invalidMimeErrorView" in {
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfullyInvalid)))

        when(mockSessionService.cache(meq("file-name"), meq(uploadedSuccessfully.name))(using any(), any()))
          .thenReturn(Future.successful(sessionPair))

        when(mockSessionService.fetch[RequestObject](meq(ERS_REQUEST_OBJECT))(using any(), any()))
          .thenReturn(Future.successful(ersRequestObject))

        when(
          mockSessionService.fetch[CheckFileType](refEq(mockErsUtil.FILE_TYPE_CACHE))(using any(), any())
        ).thenReturn(
          Future.successful(CheckFileType(Some("ods")))
        )

        setAuthMocks()
        val result = TestFileUploadController.success()(testFakeRequest)

        status(result)          mustBe UNSUPPORTED_MEDIA_TYPE
        contentAsString(result) mustBe contentAsString(
          invalidMimeError(
            ersRequestObject,
            List("test.txt"),
            "ODS"
          )
        )
      }
    }

    "return global error page" when {
      "caching file name fails" in {
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfully)))
        when(mockSessionService.cache(meq("file-name"), meq(uploadedSuccessfully.name))(using any(), any()))
          .thenReturn(Future.failed(new Exception))

        setAuthMocks()
        val result = TestFileUploadController.success()(testFakeRequest)
        checkGlobalErrorPage(result)
      }
    }

    "return file upload problem page" when {

      "file name is invalid" in {
        val filename = "Smith & Co.ods" // contains & which is invalid based on existing JS regex

        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfully.copy(name = "Smith & Co.ods"))))
        setAuthMocks()

        val result = TestFileUploadController.success()(testFakeRequest)

        checkFileUploadProblemPage(result)
      }

      "file name includes .csv" in {
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfullyCsv)))

        setAuthMocks()
        val result = TestFileUploadController.success()(testFakeRequest)
        checkMimeErrorPage(result)
      }

      "file name includes .CSV in upper case" in {
        val upperCsv = uploadedSuccessfullyCsv.copy(name = uploadedSuccessfullyCsv.name.toUpperCase)

        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(upperCsv)))

        setAuthMocks()
        val result = TestFileUploadController.success()(testFakeRequest)
        checkMimeErrorPage(result)
      }

      "file name does not contain an ods extension at all (e.g. txt)" in {
        val uploadedTxt = uploadedSuccessfully.copy(name = "somefile.TXT")

        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedTxt)))

        setAuthMocks()
        val result = TestFileUploadController.success()(testFakeRequest)
        checkFileUploadProblemPage(result)
      }
    }

    "accept an ODS file regardless of case in the file extension" in {
      val uploadedUpperOds = uploadedSuccessfully.copy(name = "Test_File.ODS")

      when(mockErsConnector.getCallbackRecord(using any(), any))
        .thenReturn(Future.successful(Some(uploadedUpperOds)))
      when(mockSessionService.cache(meq("file-name"), meq(uploadedUpperOds.name))(using any(), any()))
        .thenReturn(Future.successful(sessionPair))

      setAuthMocks()
      val result = TestFileUploadController.success()(testFakeRequest)
      status(result)           mustBe SEE_OTHER
      redirectLocation(result) mustBe Some(routes.FileUploadController.validationResults().url)
    }
  }

  "validationResults" must {
    "redirect the user to SchemeOrganiserController.schemeOrganiserPage" when {
      "Ers Meta Data is returned, callback record is uploaded successfully, remove presubmission data returns OK and validate file data returns OK" in {
        when(mockSessionService.fetch[RequestObject](anyString())(using any(), any()))
          .thenReturn(Future.successful(ersRequestObject))
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfully)))
        when(
          mockErsConnector
            .removePresubmissionData(any())(using any[RequestWithOptionalAuthContext[AnyContent]], any())
        )
          .thenReturn(Future.successful(HttpResponse(OK, "")))
        when(mockSessionService.fetch[ErsMetaData](any())(using any(), any()))
          .thenReturn(Future.successful(validErsMetaData))
        when(
          mockErsConnector.validateFileData(meq(uploadedSuccessfully), any[SchemeInfo])(using
            any[RequestWithOptionalAuthContext[AnyContent]],
            any()
          )
        )
          .thenReturn(Future.successful(HttpResponse(OK, "")))

        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        status(result)           mustBe SEE_OTHER
        redirectLocation(result) mustBe Some(
          controllers.schemeOrganiser.routes.SchemeOrganiserBasedInUkController.questionPage().url
        )
      }
    }

    "redirect the user to FileUploadController.validationFailure()" when {
      "Ers Meta Data is returned, callback record is uploaded successfully, remove presubmission data returns OK and validate file data returns BAD_REQUEST" in {
        when(mockSessionService.fetch[RequestObject](anyString())(using any(), any()))
          .thenReturn(Future.successful(ersRequestObject))
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfully)))
        when(
          mockErsConnector.removePresubmissionData(any())(using any[RequestWithOptionalAuthContext[AnyContent]], any())
        )
          .thenReturn(Future.successful(HttpResponse(OK, "")))
        when(mockSessionService.fetch[ErsMetaData](any())(using any(), any()))
          .thenReturn(Future.successful(validErsMetaData))
        when(
          mockErsConnector.validateFileData(meq(uploadedSuccessfully), any[SchemeInfo])(using
            any[RequestWithOptionalAuthContext[AnyContent]],
            any()
          )
        )
          .thenReturn(Future.successful(HttpResponse(BAD_REQUEST, "")))

        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        status(result)           mustBe SEE_OTHER
        redirectLocation(result) mustBe Some(routes.FileUploadController.validationFailure().url)
      }

      "Ers Meta Data is returned, callback record is uploaded successfully, remove presubmission data returns OK, validate file data returns BAD_REQUEST, for CSOP with Incorrect ERS Template validation error for tax year < 2023" in {
        val schemeInfo: SchemeInfo = SchemeInfo(
          testOptString.get,
          Instant.now,
          testOptString.get,
          "2014/15",
          testOptString.get,
          "CSOP"
        )

        val validErsMetaData: ErsMetaData =
          ErsMetaData(schemeInfo, "ipRef", Some("aoRef"), "empRef", Some("agentRef"), Some("sapNumber"))

        when(mockSessionService.fetch[RequestObject](anyString())(using any(), any()))
          .thenReturn(Future.successful(ersRequestObject))
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfully)))
        when(
          mockErsConnector.removePresubmissionData(any())(using any[RequestWithOptionalAuthContext[AnyContent]], any())
        )
          .thenReturn(Future.successful(HttpResponse(OK, "")))
        when(mockSessionService.fetch[ErsMetaData](any())(using any(), any()))
          .thenReturn(Future.successful(validErsMetaData))
        when(
          mockErsConnector.validateFileData(meq(uploadedSuccessfully), any[SchemeInfo])(using
            any[RequestWithOptionalAuthContext[AnyContent]],
            any()
          )
        )
          .thenReturn(Future.successful(HttpResponse(BAD_REQUEST, "Incorrect ERS Template")))

        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        status(result)           mustBe SEE_OTHER
        redirectLocation(result) mustBe Some(routes.FileUploadController.templateFailure().url)
      }
    }

    "redirect the user to FileUploadController.inCorrectERSTemplate()" when {
      "Ers Meta Data is returned, callback record is uploaded successfully, remove presubmission data returns OK, validate file data returns BAD_REQUEST, where a Incorrect ERS Template error occurs" in {
        when(mockAppConfig.useV4andV5Scheme).thenReturn(false)
        when(mockAppConfig.useV6andV7Scheme).thenReturn(true)

        val emiRequestObject: RequestObject = RequestObject(
          testOptString,
          Some("2023/24"),
          testOptString,
          Some("EMI"),
          Some("EMI"),
          testOptString,
          testOptString,
          testOptString,
          testOptString
        )
        val schemeInfo: SchemeInfo          = SchemeInfo(
          testOptString.get,
          Instant.now,
          testOptString.get,
          "2024/25",
          testOptString.get,
          "EMI"
        )
        val validErsMetaData: ErsMetaData   =
          ErsMetaData(schemeInfo, "ipRef", Some("aoRef"), "empRef", Some("agentRef"), Some("sapNumber"))

        when(mockSessionService.fetch[RequestObject](anyString())(using any(), any()))
          .thenReturn(Future.successful(emiRequestObject))
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfully)))
        when(mockErsConnector.removePresubmissionData(any())(using any(), any()))
          .thenReturn(Future.successful(HttpResponse(OK, "")))
        when(mockSessionService.fetch[ErsMetaData](any())(using any(), any()))
          .thenReturn(Future.successful(validErsMetaData))
        when(mockErsConnector.validateFileData(meq(uploadedSuccessfully), any[SchemeInfo])(using any(), any()))
          .thenReturn(
            Future.successful(HttpResponse(BAD_REQUEST, "Incorrect ERS Template - Sheet Name isn't as expected"))
          )

        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        status(result)           mustBe SEE_OTHER
        redirectLocation(result) mustBe Some(routes.FileUploadController.inCorrectERSTemplate().url)
      }
    }

    "redirect the user to FileUploadController.odsSchemeMismatchFailure()" when {
      "Ers Meta Data is returned, callback record is uploaded successfully, remove presubmission data returns OK, validate file data returns BAD_REQUEST, where a SchemeMismatchError occurs" in {
        when(mockSessionService.fetch[RequestObject](anyString())(using any(), any()))
          .thenReturn(Future.successful(ersRequestObject))
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfully)))
        when(mockErsConnector.removePresubmissionData(any())(using any(), any()))
          .thenReturn(Future.successful(HttpResponse(OK, "")))
        when(mockSessionService.fetch[ErsMetaData](any())(using any(), any()))
          .thenReturn(Future.successful(validErsMetaData))
        when(mockErsConnector.validateFileData(meq(uploadedSuccessfully), any[SchemeInfo])(using any(), any()))
          .thenReturn(
            Future.successful(
              HttpResponse(
                status = BAD_REQUEST,
                json = Json.obj(
                  "errorMessage"       -> "Incorrect ERS Template - Sheet Name isn't as expected",
                  "expectedSchemeType" -> "CSOP",
                  "requestSchemeType"  -> "SAYE"
                ),
                headers = Map("Content-Type" -> Seq("application/json"))
              )
            )
          )

        setAuthMocks()
        val result         = TestFileUploadController.validationResults()(testFakeRequest)
        val updatedSession = session(result)
        updatedSession.get("expectedScheme") mustBe Some("CSOP")
        updatedSession.get("requestScheme")  mustBe Some("SAYE")
        status(result)                       mustBe SEE_OTHER
        redirectLocation(result)             mustBe Some(routes.FileUploadController.odsSchemeMismatchFailure().url)
      }
    }

    "redirect the user to FileUploadController.templateFailure()" when {
      "Ers Meta Data is returned, callback record is uploaded successfully, remove presubmission data returns OK, validate file data returns BAD_REQUEST, for CSOP with Incorrect ERS Template validation error" in {
        when(mockSessionService.fetch[RequestObject](anyString())(using any(), any()))
          .thenReturn(Future.successful(ersRequestObject))
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfully)))
        when(mockErsConnector.removePresubmissionData(any())(using any(), any()))
          .thenReturn(Future.successful(HttpResponse(OK, "")))
        when(mockSessionService.fetch[ErsMetaData](any())(using any(), any()))
          .thenReturn(Future.successful(validErsMetaData))
        when(
          mockErsConnector.validateFileData(meq(uploadedSuccessfully), any[SchemeInfo])(using
            any[RequestWithOptionalAuthContext[AnyContent]],
            any()
          )
        )
          .thenReturn(
            Future.successful(HttpResponse(BAD_REQUEST, "Incorrect ERS Template - Sheet Name isn't as expected"))
          )

        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        status(result)           mustBe SEE_OTHER
        redirectLocation(result) mustBe Some(routes.FileUploadController.templateFailure().url)
      }

      "Ers Meta Data is returned, callback record is uploaded successfully, remove presubmission data returns OK, validate file data returns BAD_REQUEST, for CSOP with Incorrect ERS Template validation error when V6V7 enabled and V4'v5 disabled" in {
        when(mockAppConfig.useV6andV7Scheme).thenReturn(true)
        when(mockAppConfig.useV4andV5Scheme).thenReturn(false)
        when(mockSessionService.fetch[RequestObject](anyString())(using any(), any()))
          .thenReturn(Future.successful(ersRequestObject))
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(uploadedSuccessfully)))
        when(mockErsConnector.removePresubmissionData(any())(using any(), any()))
          .thenReturn(Future.successful(HttpResponse(OK, "")))
        when(mockSessionService.fetch[ErsMetaData](any())(using any(), any()))
          .thenReturn(Future.successful(validErsMetaData))
        when(
          mockErsConnector.validateFileData(meq(uploadedSuccessfully), any[SchemeInfo])(using
            any[RequestWithOptionalAuthContext[AnyContent]],
            any()
          )
        )
          .thenReturn(
            Future.successful(HttpResponse(BAD_REQUEST, "Incorrect ERS Template - Sheet Name isn't as expected"))
          )

        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        status(result)           mustBe SEE_OTHER
        redirectLocation(result) mustBe Some(routes.FileUploadController.templateFailure().url)
      }
    }

    "return global error page" when {
      "validate file returns status code other than 200 OR 400" in {
        when(
          mockErsConnector.validateFileData(meq(uploadedSuccessfully), any[SchemeInfo])(using
            any[RequestWithOptionalAuthContext[AnyContent]],
            any()
          )
        )
          .thenReturn(Future.successful(HttpResponse(NO_CONTENT, "")))

        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        checkGlobalErrorPage(result)
      }

      "remove presubmission data returns status code other than 200" in {
        when(
          mockErsConnector.removePresubmissionData(meq(validErsMetaData.schemeInfo))(using
            any[RequestWithOptionalAuthContext[AnyContent]],
            any()
          )
        )
          .thenReturn(Future.successful(HttpResponse(SERVICE_UNAVAILABLE, "")))
        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        checkGlobalErrorPage(result)
      }

      "session service throws an exception retrieving callback data" in {
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.failed(new Exception))
        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        checkGlobalErrorPage(result)
      }

      "session service returns a file which has not been successfully uploaded" in {
        when(mockErsConnector.getCallbackRecord(using any(), any))
          .thenReturn(Future.successful(Some(Failed)))
        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        checkGlobalErrorPage(result)
      }

      "cacheUtil fails to fetch metadata and returns an exception" in {
        when(mockSessionService.fetch[ErsMetaData](meq("ErsMetaData"))(using any(), any()))
          .thenReturn(Future.failed(new Exception("Expected exception")))
        setAuthMocks()
        val result = TestFileUploadController.validationResults()(testFakeRequest)
        checkGlobalErrorPage(result)
      }
    }
  }

  "failure" must {
    "be authorised" in {
      setUnauthorisedMocks()
      failure() { result =>
        status(result)               must equal(SEE_OTHER)
        redirectLocation(result).get must include("/gg/sign-in")
      }
    }

    "authorised users" must {
      "redirect to the file upload problem page" in {
        setAuthMocks()
        failure() { result =>
          status(result)          must equal(BAD_REQUEST)
          contentAsString(result) must include(testMessages("ers.file_problem.heading"))
        }
      }

      "redirect to the file size limit error page" in {
        setAuthMocks()
        val request = FakeRequest().withTarget(
          RequestTarget("123", "/file-upload/failure", Map("errorCode" -> Seq("EntityTooLarge")))
        )
        failure(request) { result =>
          status(result)          must equal(BAD_REQUEST)
          contentAsString(result) must include(
            testMessages("There is a problem – Employment Related Securities – GOV.UK")
          )
        }
      }
    }
  }

  "validationFailure" must {
    "be authorised" in {
      setUnauthorisedMocks()
      validationFailure() { result =>
        status(result)               must equal(SEE_OTHER)
        redirectLocation(result).get must include("/gg/sign-in")
      }
    }

    "authorised users" must {
      "respond with a status of OK" in {
        when(mockSessionService.fetch[RequestObject](any())(using any(), any()))
          .thenReturn(Future.successful(ersRequestObject))
        when(mockSessionService.fetch[CheckFileType](refEq("check-file-type"))(using any(), any()))
          .thenReturn(Future.successful(CheckFileType(Some("csv"))))
        setAuthMocks()
        validationFailure() { result =>
          status(result)          must be(OK)
          contentAsString(result) must include(testMessages("file_upload_errors.title"))
        }
      }
    }

    "return fileUploadErrorsView" in {
      when(mockSessionService.fetch[RequestObject](any())(using any(), any()))
        .thenReturn(Future.successful(ersRequestObject))
      when(mockSessionService.fetch[CheckFileType](refEq("check-file-type"))(using any(), any()))
        .thenReturn(Future.successful(CheckFileType(Some("ods"))))
      setAuthMocks()
      val result = TestFileUploadController.validationFailure()(testFakeRequest)
      status(result)          must be(OK)
      contentAsString(result) must include(testMessages("file_upload_errors.title"))
    }
  }

  "odsSchemeMismatchFailure" must {
    "return fileUploadErrorsOdsView when expectedScheme and requestScheme are present in session" in {
      when(mockSessionService.fetch[RequestObject](any())(using any(), any()))
        .thenReturn(Future.successful(ersRequestObject))
      when(mockSessionService.fetch[CheckFileType](refEq("check-file-type"))(using any(), any()))
        .thenReturn(Future.successful(CheckFileType(Some("ods"))))
      setAuthMocks()
      val requestWithSession = testFakeRequest.withSession(
        "expectedScheme" -> "SAYE",
        "requestScheme"  -> "CSOP"
      )
      val result             = TestFileUploadController.odsSchemeMismatchFailure()(requestWithSession)
      status(result)          must be(OK)
      contentAsString(result) must include(testMessages("file_upload_errors.scheme_mismatch.title"))
    }
  }

  "templateFailure" must {
    "be authorised" in {
      setUnauthorisedMocks()
      templateFailure() { result =>
        status(result)               must equal(SEE_OTHER)
        redirectLocation(result).get must include("/gg/sign-in")
      }
    }

    "authorised users" must {
      "respond with a status of OK" in {
        when(mockSessionService.fetch[RequestObject](any())(using any(), any()))
          .thenReturn(Future.successful(ersRequestObject))
        setAuthMocks()
        templateFailure() { result =>
          status(result)          must be(OK)
          contentAsString(result) must include(testMessages("file_upload_errors.problem.title"))
        }
      }
    }

    "return templateFailureView for 2023/24" in {
      val result = TestFileUploadController.templateFailure().apply(testFakeRequest)

      status(result)          must be(OK)
      contentAsString(result) must include(testMessages("file_upload_errors.problem.title"))
      contentAsString(result) must include(testMessages("file_upload_errors.problem.message.v5", "2023 to 2024"))
    }

    "return templateFailureView for 2022/23" in {
      when(mockSessionService.fetch[RequestObject](any())(using any(), any()))
        .thenReturn(Future.successful(ersRequestObject.copy(taxYear = Some("2022/23"))))
      val result = TestFileUploadController.templateFailure().apply(testFakeRequest)

      status(result)          must be(OK)
      contentAsString(result) must include(testMessages("file_upload_errors.problem.title"))
      contentAsString(result) must include(testMessages("file_upload_errors.problem.message.v4", "2022 to 2023"))
    }
  }

}
