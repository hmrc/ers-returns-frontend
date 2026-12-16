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
import models.upscan.*
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.stream.Materializer
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.eq as eqTo
import org.mockito.ArgumentMatchers.{eq as meq, *}
import org.mockito.Mockito.*
import org.scalatest.concurrent.ScalaFutures
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike
import org.scalatest.{BeforeAndAfterEach, OptionValues}
import org.scalatestplus.mockito.MockitoSugar
import org.scalatestplus.play.guice.GuiceOneAppPerSuite
import play.api.i18n.{MessagesApi, MessagesImpl}
import play.api.libs.json.{JsObject, Json}
import play.api.mvc.*
import play.api.mvc.request.RequestTarget
import play.api.test.FakeRequest
import play.api.test.Helpers.*
import play.api.{Logger, i18n}
import services.UpscanService
import uk.gov.hmrc.http.{HeaderCarrier, HttpResponse}
import uk.gov.hmrc.mongo.cache.CacheItem
import uk.gov.hmrc.play.audit.http.connector.AuditResult.Success
import uk.gov.hmrc.play.bootstrap.tools.LogCapturing
import utils.*
import utils.Fixtures.ersRequestObject
import views.html.*

import java.time.Instant
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Random

class CsvFileUploadControllerSpec
    extends AnyWordSpecLike
    with Matchers
    with OptionValues
    with ERSFakeApplicationConfig
    with MockitoSugar
    with BeforeAndAfterEach
    with UpscanData
    with ScalaFutures
    with ErsTestHelper
    with GuiceOneAppPerSuite
    with LogCapturing {

  val mockMCC: MessagesControllerComponents = DefaultMessagesControllerComponents(
    messagesActionBuilder,
    DefaultActionBuilder(stubBodyParser[AnyContent]()),
    cc.parsers,
    fakeApplication().injector.instanceOf[MessagesApi],
    cc.langs,
    cc.fileMimeTypes,
    ExecutionContext.global
  )

  given testMessages: MessagesImpl                             = MessagesImpl(i18n.Lang("en"), mockMCC.messagesApi)
  given mat: Materializer                                      = app.materializer
  given mockActorSystem: ActorSystem                           = app.injector.instanceOf[ActorSystem]
  val globalErrorView: global_error                            = app.injector.instanceOf[global_error]
  val upscanCsvFileUploadView: upscan_csv_file_upload          = app.injector.instanceOf[upscan_csv_file_upload]
  val fileUploadErrorsView: file_upload_errors                 = app.injector.instanceOf[file_upload_errors]
  val fileUploadProblemView: file_upload_problem               = app.injector.instanceOf[file_upload_problem]
  val fileSizeLimitErrorView: views.html.file_size_limit_error = app.injector.instanceOf[file_size_limit_error]
  val invalidMimeError: views.html.invalid_mime_error          = app.injector.instanceOf[invalid_mime_error]

  lazy val wrongCsvFileTypeView: views.html.wrong_csv_file_type =
    app.injector.instanceOf[views.html.wrong_csv_file_type]

  val mockUpscanService: UpscanService      = mock[UpscanService]
  val ersUtil: ERSUtil                      = new ERSUtil(mockAppConfig)
  val csvFileUploadControllerLogger: Logger = Logger(classOf[CsvFileUploadController])

  lazy val csvFileUploadController: CsvFileUploadController =
    new CsvFileUploadController(
      mockMCC,
      mockErsConnector,
      mockUpscanService,
      mockSessionService,
      mockAuditEvents,
      globalErrorView,
      upscanCsvFileUploadView,
      fileSizeLimitErrorView,
      fileUploadErrorsView,
      fileUploadProblemView,
      invalidMimeError,
      wrongCsvFileTypeView,
      testAuthAction
    )(using ec, ersUtil = ersUtil, mockAppConfig, mockActorSystem) {
      override lazy val allCsvFilesCacheRetryAmount: Int = 1
      override val logger: Logger                        = csvFileUploadControllerLogger
    }

  override def beforeEach(): Unit =
    setAuthMocks()

  when(mockSessionService.fetch[RequestObject](refEq(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any()))
    .thenReturn(Future.successful(ersRequestObject))

  when(
    mockSessionService.fetch[ErsMetaData](refEq(mockErsUtil.ERS_METADATA))(using any(), any())
  ).thenReturn(
    Future.successful(ErsMetaData(SchemeInfo("", Instant.now, "", "", "", ""), "", None, "", None, None))
  )

  when(mockAuditEvents.auditSelectedCsvRadioButtons(any())(using any())).thenReturn(Future.successful(Success))

  "uploadFilePage" should {

    "display file upload page" when {
      "form data is successfully retrieved from upscan" in {
        when(
          mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any())
        ).thenReturn(Future.successful(notStartedUpscanCsvFilesList))
        when(mockUpscanService.getUpscanFormDataCsv(UploadId(anyString()), any())(using any(), any())) thenReturn Future
          .successful(UpscanInitiateResponse(Reference("Reference"), "postTarget", formFields = Map()))

        val result = csvFileUploadController.uploadFilePage()(testFakeRequest)
        status(result)        shouldBe OK
        contentAsString(result) should include(testMessages("csv_file_upload.upload_your_file", ""))
      }
    }

    "display global error page" when {
      "upscanService throws an exception" in {
        val upscanCsvFilesCallbackList: UpscanCsvFilesCallbackList = UpscanCsvFilesCallbackList(
          List(
            UpscanCsvFilesCallback(testUploadId, "file1", NotStarted),
            UpscanCsvFilesCallback(UploadId("ID2"), "file4", NotStarted)
          )
        )
        when(
          mockSessionService.fetch[UpscanCsvFilesCallbackList](meq("check-csv-files"))(using any(), any())
        ) thenReturn Future.successful(upscanCsvFilesCallbackList)

        when(mockUpscanService.getUpscanFormDataCsv(UploadId(anyString()), any())(using any(), any()))
          .thenReturn(Future.failed(new Exception("Expected exception")))

        val result = csvFileUploadController.uploadFilePage()(testFakeRequest)
        status(result)        shouldBe INTERNAL_SERVER_ERROR
        contentAsString(result) should include(testMessages("ers.global_errors.title"))
      }

      "fetching cache data throws an exception" in {
        when(mockSessionService.fetch[UpscanCsvFilesCallbackList](meq("check-csv-files"))(using any(), any()))
          .thenReturn(Future.failed(new Exception("Expected exception")))

        val result = csvFileUploadController.uploadFilePage()(testFakeRequest)
        status(result)        shouldBe INTERNAL_SERVER_ERROR
        contentAsString(result) should include(testMessages("ers.global_errors.title"))
      }

      "there are no files to upload" in {
        val upscanCsvFilesCallbackList: UpscanCsvFilesCallbackList = UpscanCsvFilesCallbackList(
          List(
            UpscanCsvFilesCallback(testUploadId, "file1", InProgress)
          )
        )
        when(
          mockSessionService.fetch[UpscanCsvFilesCallbackList](meq("check-csv-files"))(using any(), any())
        ) thenReturn Future.successful(upscanCsvFilesCallbackList)

        val result = csvFileUploadController.uploadFilePage()(testFakeRequest)

        status(result)        shouldBe INTERNAL_SERVER_ERROR
        contentAsString(result) should include(testMessages("ers.global_errors.title"))
      }
    }

    val upscanCsopIds: List[UpscanIds] = List(
      UpscanIds(UploadId("123"), "file0", NotStarted),
      UpscanIds(UploadId("456"), "file1", NotStarted),
      UpscanIds(UploadId("789"), "file2", NotStarted)
    )

    "uploadFilePage when useV4andV5Scheme is enabled" should {

      "log the selected V4 OTHER csv files" in {
        when(mockAppConfig.useV4andV5Scheme).thenReturn(true)
        when(mockAppConfig.useV6andV7Scheme).thenReturn(false)
        val expectedLogMessage = "[CsvFileUploadController][uploadFilePage] The following files were selected to be " +
          "uploaded: Other_Grants_V4.csv, Other_Options_V4.csv, Other_Acquisition_V4.csv"

        when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
          .thenReturn(Future.successful(UpscanCsvFilesList(upscanCsopIds)))

        withCaptureOfLoggingFrom(csvFileUploadControllerLogger) { captureEvents =>
          await(csvFileUploadController.uploadFilePage()(testFakeRequest))
          assert(captureEvents.exists(_.getMessage.contains(expectedLogMessage)))
        }

        verify(mockAuditEvents, times(1)).auditSelectedCsvRadioButtons(
          meq(List("Other_Grants_V4.csv", "Other_Options_V4.csv", "Other_Acquisition_V4.csv"))
        )(using any())
      }

      "log the selected csv files for CSOP V5" in {
        when(mockAppConfig.useV4andV5Scheme).thenReturn(true)
        when(mockAppConfig.useV6andV7Scheme).thenReturn(false)
        val csopV5RequestObject = ersRequestObject.copy(
          taxYear = Some("2024/25"),
          schemeName = Some("Csop"),
          schemeType = Some("CSOP")
        )

        when(mockSessionService.fetch[RequestObject](refEq(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any()))
          .thenReturn(Future.successful(csopV5RequestObject))

        val expectedLogMessage = "[CsvFileUploadController][uploadFilePage] The following files were selected to be " +
          "uploaded: CSOP_OptionsGranted_V5.csv, CSOP_OptionsRCL_V5.csv, CSOP_OptionsExercised_V5.csv"

        when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
          .thenReturn(Future.successful(UpscanCsvFilesList(upscanCsopIds)))

        withCaptureOfLoggingFrom(csvFileUploadControllerLogger) { captureEvents =>
          await(csvFileUploadController.uploadFilePage()(testFakeRequest))
          assert(captureEvents.exists(_.getMessage.contains(expectedLogMessage)))
        }

        verify(mockAuditEvents, times(1)).auditSelectedCsvRadioButtons(
          meq(List("CSOP_OptionsGranted_V5.csv", "CSOP_OptionsRCL_V5.csv", "CSOP_OptionsExercised_V5.csv"))
        )(using any())

      }
    }

    "uploadFilePage when useV6andV7Scheme is enabled" should {

      "log the selected csv files for SIP V7" in {
        when(mockAppConfig.useV4andV5Scheme).thenReturn(false)
        when(mockAppConfig.useV6andV7Scheme).thenReturn(true)
        val sipV7RequestObject = ersRequestObject.copy(
          taxYear = Some("2024/25"),
          schemeName = Some("Sip"),
          schemeType = Some("SIP")
        )

        when(mockSessionService.fetch[RequestObject](refEq(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any()))
          .thenReturn(Future.successful(sipV7RequestObject))

        val upscanSipIds: List[UpscanIds] = List(
          UpscanIds(UploadId("123"), "file0", NotStarted),
          UpscanIds(UploadId("456"), "file1", NotStarted)
        )
        val expectedLogMessage            = "[CsvFileUploadController][uploadFilePage] The following files were selected to be " +
          "uploaded: SIP_Awards_V7.csv, SIP_Out_V7.csv"

        when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
          .thenReturn(Future.successful(UpscanCsvFilesList(upscanSipIds)))

        withCaptureOfLoggingFrom(csvFileUploadControllerLogger) { captureEvents =>
          await(csvFileUploadController.uploadFilePage()(testFakeRequest))
          assert(captureEvents.exists(_.getMessage.contains(expectedLogMessage)))
        }

        verify(mockAuditEvents, times(1)).auditSelectedCsvRadioButtons(
          meq(List("SIP_Awards_V7.csv", "SIP_Out_V7.csv"))
        )(using any[HeaderCarrier])

      }

      "log the selected csv files for SAYE V7" in {
        when(mockAppConfig.useV4andV5Scheme).thenReturn(false)
        when(mockAppConfig.useV6andV7Scheme).thenReturn(true)

        val sayeV7RequestObject = ersRequestObject.copy(
          taxYear = Some("2024/25"),
          schemeName = Some("Saye"),
          schemeType = Some("SAYE")
        )

        when(mockSessionService.fetch[RequestObject](refEq(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any()))
          .thenReturn(Future.successful(sayeV7RequestObject))

        val upscanSipIds: List[UpscanIds] = List(
          UpscanIds(UploadId("123"), "file0", NotStarted),
          UpscanIds(UploadId("456"), "file1", NotStarted),
          UpscanIds(UploadId("789"), "file2", NotStarted)
        )
        val expectedLogMessage            =
          "[CsvFileUploadController][uploadFilePage] The following files were selected to be uploaded: " +
            "SAYE_Granted_V7.csv, SAYE_RCL_V7.csv, SAYE_Exercised_V7.csv"

        when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
          .thenReturn(Future.successful(UpscanCsvFilesList(upscanSipIds)))

        withCaptureOfLoggingFrom(csvFileUploadControllerLogger) { captureEvents =>
          await(csvFileUploadController.uploadFilePage()(testFakeRequest))
          assert(captureEvents.exists(_.getMessage.contains(expectedLogMessage)))
        }

        verify(mockAuditEvents, times(1)).auditSelectedCsvRadioButtons(
          meq(
            List(
              "SAYE_Granted_V7.csv",
              "SAYE_RCL_V7.csv",
              "SAYE_Exercised_V7.csv"
            )
          )
        )(using any[HeaderCarrier])

      }

      "log the selected csv files for EMI V7" in {
        when(mockAppConfig.useV4andV5Scheme).thenReturn(false)
        when(mockAppConfig.useV6andV7Scheme).thenReturn(true)

        val emiV7RequestObject = ersRequestObject.copy(
          taxYear = Some("2024/25"),
          schemeName = Some("Emi"),
          schemeType = Some("EMI")
        )

        when(mockSessionService.fetch[RequestObject](refEq(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any()))
          .thenReturn(Future.successful(emiV7RequestObject))

        val upscanSipIds: List[UpscanIds] = List(
          UpscanIds(UploadId("123"), "file0", NotStarted),
          UpscanIds(UploadId("456"), "file1", NotStarted),
          UpscanIds(UploadId("789"), "file2", NotStarted),
          UpscanIds(UploadId("000"), "file3", NotStarted),
          UpscanIds(UploadId("745"), "file4", NotStarted)
        )
        val expectedLogMessage            =
          "[CsvFileUploadController][uploadFilePage] The following files were selected to be uploaded: " +
            "EMI40_Adjustments_V7.csv, EMI40_Replaced_V7.csv, EMI40_RLC_V7.csv, EMI40_NonTaxable_V7.csv, EMI40_Taxable_V7.csv"

        when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
          .thenReturn(Future.successful(UpscanCsvFilesList(upscanSipIds)))

        withCaptureOfLoggingFrom(csvFileUploadControllerLogger) { captureEvents =>
          await(csvFileUploadController.uploadFilePage()(testFakeRequest))
          assert(captureEvents.exists(_.getMessage.contains(expectedLogMessage)))
        }

        verify(mockAuditEvents, times(1)).auditSelectedCsvRadioButtons(
          meq(
            List(
              "EMI40_Adjustments_V7.csv",
              "EMI40_Replaced_V7.csv",
              "EMI40_RLC_V7.csv",
              "EMI40_NonTaxable_V7.csv",
              "EMI40_Taxable_V7.csv"
            )
          )
        )(using any[HeaderCarrier])

      }

      "log the selected csv files for CSOP V7" in {
        when(mockAppConfig.useV4andV5Scheme).thenReturn(false)
        when(mockAppConfig.useV6andV7Scheme).thenReturn(true)

        val csopV7RequestObject = ersRequestObject.copy(
          taxYear = Some("2024/25"),
          schemeName = Some("Csop"),
          schemeType = Some("CSOP")
        )

        when(mockSessionService.fetch[RequestObject](refEq(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any()))
          .thenReturn(Future.successful(csopV7RequestObject))

        val expectedLogMessage =
          "[CsvFileUploadController][uploadFilePage] The following files were selected to be uploaded: " +
            "CSOP_OptionsGranted_V7.csv, CSOP_OptionsRCL_V7.csv, CSOP_OptionsExercised_V7.csv"

        when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
          .thenReturn(Future.successful(UpscanCsvFilesList(upscanCsopIds)))

        withCaptureOfLoggingFrom(csvFileUploadControllerLogger) { captureEvents =>
          await(csvFileUploadController.uploadFilePage()(testFakeRequest))
          assert(captureEvents.exists(_.getMessage.contains(expectedLogMessage)))
        }

        verify(mockAuditEvents, times(1)).auditSelectedCsvRadioButtons(
          meq(
            List(
              "CSOP_OptionsGranted_V7.csv",
              "CSOP_OptionsRCL_V7.csv",
              "CSOP_OptionsExercised_V7.csv"
            )
          )
        )(using any[HeaderCarrier])

      }

      "log the selected csv files for CSOP V6" in {
        when(mockAppConfig.useV4andV5Scheme).thenReturn(false)
        when(mockAppConfig.useV6andV7Scheme).thenReturn(true)

        val csopV6RequestObject = ersRequestObject.copy(
          taxYear = Some("2021/22"),
          schemeName = Some("Csop"),
          schemeType = Some("CSOP")
        )

        when(mockSessionService.fetch[RequestObject](refEq(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any()))
          .thenReturn(Future.successful(csopV6RequestObject))

        val expectedLogMessage =
          "[CsvFileUploadController][uploadFilePage] The following files were selected to be uploaded: " +
            "CSOP_OptionsGranted_V6.csv, CSOP_OptionsRCL_V6.csv, CSOP_OptionsExercised_V6.csv"

        when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
          .thenReturn(Future.successful(UpscanCsvFilesList(upscanCsopIds)))

        withCaptureOfLoggingFrom(csvFileUploadControllerLogger) { captureEvents =>
          await(csvFileUploadController.uploadFilePage()(testFakeRequest))
          assert(captureEvents.exists(_.getMessage.contains(expectedLogMessage)))
        }

        verify(mockAuditEvents, times(1)).auditSelectedCsvRadioButtons(
          meq(
            List(
              "CSOP_OptionsGranted_V6.csv",
              "CSOP_OptionsRCL_V6.csv",
              "CSOP_OptionsExercised_V6.csv"
            )
          )
        )(using any[HeaderCarrier])

      }

    }
  }

  "success" should {
    "update the cache for the relevant uploadId to InProgress" in {
      val updatedCallbackCaptor: ArgumentCaptor[UpscanCsvFilesList] =
        ArgumentCaptor.forClass(classOf[UpscanCsvFilesList])
      when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
        .thenReturn(Future.successful(notStartedUpscanCsvFilesList))
      when(
        mockSessionService
          .cache[UpscanCsvFilesList](meq("csv-files-upload"), updatedCallbackCaptor.capture())(using any(), any())
      )
        .thenReturn(Future.successful(sessionPair))

      await(csvFileUploadController.success(testUploadId)(testFakeRequest))
      updatedCallbackCaptor.getValue shouldBe inProgressUpscanCsvFilesList
    }

    "redirect the user to validation results" when {
      "no file in the cache has UploadStatus of NotStarted after update" in {
        when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
          .thenReturn(Future.successful(notStartedUpscanCsvFilesList))
        when(mockSessionService.cache(meq("csv-files-upload"), any[UpscanCsvFilesList])(using any(), any()))
          .thenReturn(Future.successful(sessionPair))

        val result = csvFileUploadController.success(testUploadId)(testFakeRequest)
        status(result)           shouldBe SEE_OTHER
        redirectLocation(result) shouldBe Some(controllers.routes.CsvFileUploadController.validationResults().url)
      }
    }
  }

  "redirect the user to upload a file" when {
    "a file in the cache has an UploadStatus of NotStarted after update" in {
      when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
        .thenReturn(Future.successful(multipleNotStartedUpscanCsvFilesList))
      when(mockSessionService.cache(meq("csv-files-upload"), any[UpscanCsvFilesList])(using any(), any()))
        .thenReturn(Future.successful(sessionPair))
      val result = csvFileUploadController.success(testUploadId)(testFakeRequest)
      status(result)           shouldBe SEE_OTHER
      redirectLocation(result) shouldBe Some(controllers.routes.CsvFileUploadController.uploadFilePage().url)

    }
  }

  "display global error page" when {
    "Fetching the cache fails" in {
      when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
        .thenReturn(Future.failed(new Exception("Expected Exception")))

      val result = csvFileUploadController.success(testUploadId)(testFakeRequest)
      status(result)        shouldBe INTERNAL_SERVER_ERROR
      contentAsString(result) should include(testMessages("ers.global_errors.title"))
    }

    "saving the cache fails" in {
      when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
        .thenReturn(Future.successful(multipleNotStartedUpscanCsvFilesList))
      when(mockSessionService.cache(meq("csv-files-upload"), any[UpscanCsvFilesCallbackList])(using any(), any()))
        .thenReturn(Future.failed(new Exception("Expected Exception")))

      val result = csvFileUploadController.success(testUploadId)(testFakeRequest)
      status(result)        shouldBe INTERNAL_SERVER_ERROR
      contentAsString(result) should include(testMessages("ers.global_errors.title"))
    }
  }

  "calling failure" should {
    "redirect for unauthorised users to login page" in {
      setUnauthorisedMocks()
      val result = csvFileUploadController.failure().apply(FakeRequest("GET", ""))
      status(result)                                                        shouldBe SEE_OTHER
      result.futureValue.header.headers("Location").contains("/gg/sign-in") shouldBe true
    }
    "redirect users to the file upload problem page" in {
      val result = contentAsString(csvFileUploadController.failure().apply(FakeRequest("GET", "")))
      assert(result.contains(testMessages("ers.file_problem.heading")))
    }

    "redirect to the file size limit error page" in {
      val request = FakeRequest().withTarget(
        RequestTarget("123", "/file-upload/failure", Map("errorCode" -> Seq("EntityTooLarge")))
      )
      val result  = contentAsString(csvFileUploadController.failure().apply(request))
      assert(result.contains(testMessages("There is a problem – Employment Related Securities – GOV.UK")))
    }
  }

  "calling validationFailure" should {
    "redirect for unauthorised users to login page" in {
      setUnauthorisedMocks()
      val result = csvFileUploadController.validationFailure().apply(FakeRequest("GET", ""))
      status(result)                                                        shouldBe SEE_OTHER
      result.futureValue.header.headers("Location").contains("/gg/sign-in") shouldBe true
    }

    "show the result of processValidationFailure() for authorised users" in {
      when(
        mockSessionService.fetch[RequestObject](refEq(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any())
      ).thenReturn(
        Future.successful(ersRequestObject)
      )
      when(
        mockSessionService.fetch[CheckFileType](refEq(mockErsUtil.FILE_TYPE_CACHE))(using any(), any())
      ).thenReturn(
        Future.successful(CheckFileType(Some("csv")))
      )
      val result = csvFileUploadController.validationFailure()(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      status(result)        shouldBe OK
      contentAsString(result) should include(testMessages("file_upload_errors.title"))
    }

  }

  "calling processValidationFailure" should {

    lazy val csvFileUploadController: CsvFileUploadController =
      new CsvFileUploadController(
        mockMCC,
        mockErsConnector,
        mockUpscanService,
        mockSessionService,
        mockAuditEvents,
        globalErrorView,
        upscanCsvFileUploadView,
        fileSizeLimitErrorView,
        fileUploadErrorsView,
        fileUploadProblemView,
        invalidMimeError,
        wrongCsvFileTypeView,
        testAuthAction
      ) {
        override lazy val allCsvFilesCacheRetryAmount: Int = 1
      }

    "return Ok if fetching CheckFileType from cache is successful" in {
      when(
        mockSessionService.fetch[RequestObject](refEq(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any())
      ).thenReturn(
        Future.successful(ersRequestObject)
      )
      when(
        mockSessionService.fetch[CheckFileType](refEq(mockErsUtil.FILE_TYPE_CACHE))(using any(), any())
      ).thenReturn(
        Future.successful(CheckFileType(Some("csv")))
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController.processValidationFailure()(using authRequest)
      status(result)        shouldBe OK
      contentAsString(result) should include(testMessages("file_upload_errors.title"))
    }

    "return the globalErrorPage if fetching CheckFileType from cache fails" in {
      when(
        mockSessionService.fetch[CheckFileType](refEq("check-file-type"))(using any(), any())
      ).thenReturn(
        Future.failed(new RuntimeException)
      )
      when(
        mockSessionService.fetch[RequestObject](any())(using any(), any())
      ).thenReturn(
        Future.successful(ersRequestObject)
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController.processValidationFailure()(using authRequest)
      status(result)          shouldBe 500
      contentAsString(result) shouldBe contentAsString(
        Future.successful(csvFileUploadController.getGlobalErrorPage(using testFakeRequest, testMessages))
      )
    }

    "return the globalErrorPage if fetching requestObject from cache fails" in {
      when(
        mockSessionService.fetch[CheckFileType](refEq("check-file-type"))(using any(), any())
      ).thenReturn(
        Future.successful(CheckFileType(Some("csv")))
      )
      when(
        mockSessionService.fetch[RequestObject](any())(using any(), any())
      ).thenReturn(
        Future.failed(new Exception)
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController.processValidationFailure()(using authRequest)
      status(result)          shouldBe 500
      contentAsString(result) shouldBe contentAsString(
        Future.successful(csvFileUploadController.getGlobalErrorPage(using testFakeRequest, testMessages))
      )
    }

  }

  "calling validationResults" should {

    lazy val csvFileUploadController: CsvFileUploadController =
      new CsvFileUploadController(
        mockMCC,
        mockErsConnector,
        mockUpscanService,
        mockSessionService,
        mockAuditEvents,
        globalErrorView,
        upscanCsvFileUploadView,
        fileSizeLimitErrorView,
        fileUploadErrorsView,
        fileUploadProblemView,
        invalidMimeError,
        wrongCsvFileTypeView,
        testAuthAction
      ) {
        override def processValidationResults()(using
          request: RequestWithOptionalAuthContext[AnyContent],
          hc: HeaderCarrier
        ): Future[Result] = Future(Ok)
        override lazy val allCsvFilesCacheRetryAmount: Int = 1
      }

    "redirect for unauthorised users to login page" in {
      reset(mockAuthConnector)
      setUnauthorisedMocks()
      val result = csvFileUploadController.validationResults().apply(FakeRequest("GET", ""))
      status(result)                                                        shouldBe SEE_OTHER
      result.futureValue.header.headers("Location").contains("/gg/sign-in") shouldBe true
    }

    "show the result of processValidationFailure() for authorised users" in {
      val result = csvFileUploadController.validationResults()(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      status(result) shouldBe OK
    }

  }

  "calling processValidationResults" should {

    lazy val csvFileUploadController: CsvFileUploadController =
      new CsvFileUploadController(
        mockMCC,
        mockErsConnector,
        mockUpscanService,
        mockSessionService,
        mockAuditEvents,
        globalErrorView,
        upscanCsvFileUploadView,
        fileSizeLimitErrorView,
        fileUploadErrorsView,
        fileUploadProblemView,
        invalidMimeError,
        wrongCsvFileTypeView,
        testAuthAction
      ) {
        override def removePresubmissionData(schemeInfo: SchemeInfo)(using
          request: RequestWithOptionalAuthContext[AnyContent],
          hc: HeaderCarrier
        ): Future[Result] = Future(Ok)
        override lazy val allCsvFilesCacheRetryAmount: Int = 1
      }

    "return result of removePresubmissionData if fetching from the cache is successful" in {
      when(
        mockSessionService.fetch[RequestObject](refEq(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any())
      ).thenReturn(
        Future.successful(ersRequestObject)
      )
      when(
        mockSessionService.fetch[ErsMetaData](refEq(mockErsUtil.ERS_METADATA))(using any(), any())
      ).thenReturn(
        Future.successful(ErsMetaData(SchemeInfo("", Instant.now, "", "", "", ""), "", None, "", None, None))
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController.processValidationResults()(using authRequest, hc)
      status(result) shouldBe OK
    }

    "direct to ers errors page if fetching metaData from cache fails" in {
      when(
        mockSessionService.fetch[ErsMetaData](anyString())(using any(), any())
      ).thenReturn(
        Future.failed(new RuntimeException)
      )

      when(
        mockSessionService.fetch[RequestObject](any())(using any(), any())
      ).thenReturn(
        Future.successful(ersRequestObject)
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      status(csvFileUploadController.processValidationResults()(using authRequest, hc))

    }

    "direct to ers errors page if fetching requestObject from cache fails" in {
      when(
        mockSessionService.fetch[ErsMetaData](anyString())(using any(), any())
      ).thenReturn(
        Future.successful(ErsMetaData(SchemeInfo("", Instant.now, "", "", "", ""), "", None, "", None, None))
      )

      when(
        mockSessionService.fetch[RequestObject](anyString())(using any(), any())
      ).thenReturn(
        Future.failed(new Exception)
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      status(csvFileUploadController.processValidationResults()(using authRequest, hc))

    }

  }

  "calling removePresubmissionData" should {
    lazy val csvFileUploadController: CsvFileUploadController =
      new CsvFileUploadController(
        mockMCC,
        mockErsConnector,
        mockUpscanService,
        mockSessionService,
        mockAuditEvents,
        globalErrorView,
        upscanCsvFileUploadView,
        fileSizeLimitErrorView,
        fileUploadErrorsView,
        fileUploadProblemView,
        invalidMimeError,
        wrongCsvFileTypeView,
        testAuthAction
      ) {
        override def extractCsvCallbackData(schemeInfo: SchemeInfo)(using
          request: RequestWithOptionalAuthContext[AnyContent],
          hc: HeaderCarrier
        ): Future[Result] = Future(Redirect(""))
        override lazy val allCsvFilesCacheRetryAmount: Int = 1
      }

    "return the result of extractCsvCallbackData if deleting presubmission data is successful" in {
      reset(mockErsConnector)
      when(
        mockErsConnector.removePresubmissionData(any[SchemeInfo]())(using any(), any())
      ).thenReturn(
        Future.successful(HttpResponse(OK, ""))
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController.removePresubmissionData(mock[SchemeInfo])(using authRequest, hc)
      status(result)                                           shouldBe SEE_OTHER
      result.futureValue.header.headers("Location").equals("") shouldBe true
    }

    "return Internal Server Error and show error page if deleting presubmission data fails" in {
      reset(mockErsConnector)
      when(
        mockErsConnector.removePresubmissionData(any[SchemeInfo]())(using any(), any())
      ).thenReturn(
        Future.successful(HttpResponse(INTERNAL_SERVER_ERROR, ""))
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController.removePresubmissionData(mock[SchemeInfo])(using authRequest, hc)
      status(result) shouldBe INTERNAL_SERVER_ERROR
    }

    "direct to ers errors page if deleting presubmission data throws exception" in {
      reset(mockErsConnector)
      when(
        mockErsConnector.removePresubmissionData(any[SchemeInfo]())(using any(), any())
      ).thenReturn(
        Future.failed(new RuntimeException)
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      contentAsBytes(
        csvFileUploadController.removePresubmissionData(mock[SchemeInfo])(using authRequest, hc)
      ) shouldBe contentAsBytes(Future(csvFileUploadController.getGlobalErrorPage(using testFakeRequest, testMessages)))

    }

  }

  "calling extractCsvCallbackData" should {
    def csvFileUploadControllerWithRetry(retryTimes: Int): CsvFileUploadController =
      new CsvFileUploadController(
        mockMCC,
        mockErsConnector,
        mockUpscanService,
        mockSessionService,
        mockAuditEvents,
        globalErrorView,
        upscanCsvFileUploadView,
        fileSizeLimitErrorView,
        fileUploadErrorsView,
        fileUploadProblemView,
        invalidMimeError,
        wrongCsvFileTypeView,
        testAuthAction
      ) {
        override lazy val allCsvFilesCacheRetryAmount: Int = retryTimes

        override def checkFileNames(csvCallbackData: List[UploadedSuccessfully], schemeInfo: SchemeInfo)(using
          request: RequestWithOptionalAuthContext[AnyContent],
          hc: HeaderCarrier
        ): Future[Result] = Future.successful(Ok("Validated"))
      }

    lazy val csvFileUploadController = csvFileUploadControllerWithRetry(1)

    "return global error page" when {
      "fetching data from cache util fails" in {
        when(mockSessionService.fetch[UpscanCsvFilesCallbackList](anyString())(using any(), any()))
          .thenReturn(Future.failed(new RuntimeException))

        val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
        contentAsString(
          csvFileUploadController.extractCsvCallbackData(Fixtures.EMISchemeInfo)(using authRequest, hc)
        ) shouldBe contentAsString(
          Future(csvFileUploadController.getGlobalErrorPage(using testFakeRequest, testMessages))
        )
      }

      "data is missing from the cache map" in {
        when(
          mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any())
        ).thenReturn(Future.successful(multipleInPrgoressUpscanCsvFilesList))
        when(
          mockSessionService.fetchAll()(using any())
        ) thenReturn Future.successful(
          CacheItem(
            "id",
            Json
              .toJson(
                Map(
                  s"${"check-csv-files"}-${testUploadId.value}" ->
                    Json.toJson(asUploadStatus(uploadedSuccessfully))
                )
              )
              .as[JsObject],
            Instant.now(),
            Instant.now()
          )
        )
        when(
          mockSessionService.cache(any(), any())(using any(), any())
        ) thenReturn Future.successful(sessionPair)

        val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
        val result      = csvFileUploadController.extractCsvCallbackData(Fixtures.EMISchemeInfo)(using authRequest, hc)
        status(result)          shouldBe INTERNAL_SERVER_ERROR
        contentAsString(result) shouldBe contentAsString(
          Future(csvFileUploadController.getGlobalErrorPage(using testFakeRequest, testMessages))
        )
      }
    }

    "call the cache multiple times when the data does not exist the first time" in {
      reset(mockErsUtil, mockSessionService)
      when(mockErsUtil.CHECK_CSV_FILES).thenReturn("check-csv-files")
      when(mockErsUtil.CSV_FILES_UPLOAD).thenReturn("csv-files-upload")

      when(mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any()))
        .thenReturn(Future.successful(multipleInPrgoressUpscanCsvFilesList))

      when(mockSessionService.fetchAll()(using any())).thenReturn(
        Future(
          CacheItem(
            "id",
            Json
              .toJson(
                Map(
                  s"${"check-csv-files"}-${testUploadId.value}" ->
                    Json.toJson(asUploadStatus(uploadedSuccessfully))
                )
              )
              .as[JsObject],
            Instant.now(),
            Instant.now()
          )
        ),
        Future(
          CacheItem(
            "id",
            Json
              .toJson(
                Map(
                  s"${"check-csv-files"}-${testUploadId.value}" -> Json.toJson(asUploadStatus(uploadedSuccessfully)),
                  s"${"check-csv-files"}-ID1"                   -> Json.toJson(asUploadStatus(uploadedSuccessfully))
                )
              )
              .as[JsObject],
            Instant.now(),
            Instant.now()
          )
        )
      )
      when(mockSessionService.cache(any(), any())(using any(), any())).thenReturn(Future.successful(sessionPair))

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      await(csvFileUploadControllerWithRetry(3).extractCsvCallbackData(Fixtures.EMISchemeInfo)(using authRequest, hc))
      verify(mockSessionService, times(2)).fetchAll()(using any())
    }

    "return the result of validateCsv if fetching from cache is successful for one file" in {
      reset(mockErsUtil, mockSessionService)
      when(mockErsUtil.CHECK_CSV_FILES).thenReturn("check-csv-files")
      when(mockErsUtil.CSV_FILES_UPLOAD).thenReturn("csv-files-upload")

      when(
        mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any())
      ).thenReturn(Future.successful(inProgressUpscanCsvFilesList))
      when(
        mockSessionService.fetchAll()(using any())
      ) thenReturn Future.successful(
        CacheItem(
          "id",
          Json
            .toJson(
              Map(
                s"${"check-csv-files"}-${testUploadId.value}" ->
                  Json.toJson(asUploadStatus(uploadedSuccessfullyCsv))
              )
            )
            .as[JsObject],
          Instant.now(),
          Instant.now()
        )
      )
      when(
        mockSessionService.cache(any(), any())(using any(), any())
      ) thenReturn Future.successful(sessionPair)

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      =
        csvFileUploadControllerWithRetry(3).extractCsvCallbackData(Fixtures.EMISchemeInfo)(using authRequest, hc)

      status(result)          shouldBe OK
      contentAsString(result) shouldBe "Validated"

      verify(mockSessionService, times(1)).fetchAll()(using any())
    }

    "return the result of validateCsv if fetching from cache is successful for multiple files" in {
      when(
        mockSessionService.fetch[UpscanCsvFilesList](meq("csv-files-upload"))(using any(), any())
      ).thenReturn(Future.successful(multipleInPrgoressUpscanCsvFilesList))
      when(
        mockSessionService.fetchAll()(using any())
      ) thenReturn Future.successful(
        CacheItem(
          "id",
          Json
            .toJson(
              Map(
                s"${"check-csv-files"}-${testUploadId.value}" -> Json.toJson(asUploadStatus(uploadedSuccessfullyCsv)),
                s"${"check-csv-files"}-ID1"                   -> Json.toJson(asUploadStatus(uploadedSuccessfullyCsv))
              )
            )
            .as[JsObject],
          Instant.now(),
          Instant.now()
        )
      )
      when(
        mockSessionService.cache(any(), any())(using any(), any())
      ) thenReturn Future.successful(sessionPair)

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController.extractCsvCallbackData(Fixtures.EMISchemeInfo)(using authRequest, hc)
      status(result)          shouldBe OK
      contentAsString(result) shouldBe "Validated"
    }

    "direct to ers errors" when {
      "fetching from cache is successful but there is no callbackData" in {
        when(
          mockSessionService.fetch[UpscanCsvFilesCallbackList](anyString())(using any(), any())
        ).thenReturn(Future.successful(UpscanCsvFilesCallbackList(List())))

        val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
        contentAsString(
          csvFileUploadController.extractCsvCallbackData(Fixtures.EMISchemeInfo)(using authRequest, hc)
        ) shouldBe contentAsString(
          Future(csvFileUploadController.getGlobalErrorPage(using testFakeRequest, testMessages))
        )
      }

      "one of the files are not complete" in {
        when(
          mockSessionService.fetch[UpscanCsvFilesCallbackList](anyString())(using any(), any())
        ).thenReturn(Future.successful(UpscanCsvFilesCallbackList(List())))

        val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
        contentAsString(
          csvFileUploadController.extractCsvCallbackData(Fixtures.EMISchemeInfo)(using authRequest, hc)
        ) shouldBe contentAsString(
          Future(csvFileUploadController.getGlobalErrorPage(using testFakeRequest, testMessages))
        )
      }
    }

  }

  "calling validateCsv" should {

    lazy val csvFileUploadController: CsvFileUploadController =
      new CsvFileUploadController(
        mockMCC,
        mockErsConnector,
        mockUpscanService,
        mockSessionService,
        mockAuditEvents,
        globalErrorView,
        upscanCsvFileUploadView,
        fileSizeLimitErrorView,
        fileUploadErrorsView,
        fileUploadProblemView,
        invalidMimeError,
        wrongCsvFileTypeView,
        testAuthAction
      ) {
        override lazy val allCsvFilesCacheRetryAmount: Int = 1
      }

    "redirect to schemeOrganiserPage if validating is successful" in {
      reset(mockErsConnector)
      when(
        mockErsConnector.validateCsvFileData(any[List[UploadedSuccessfully]](), any[SchemeInfo]())(using any(), any())
      ).thenReturn(
        Future.successful(HttpResponse(OK, ""))
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      =
        csvFileUploadController.validateCsv(mock[List[UploadedSuccessfully]], mock[SchemeInfo])(using authRequest, hc)
      status(result)         shouldBe SEE_OTHER
      result.futureValue.header
        .headers("Location") shouldBe controllers.schemeOrganiser.routes.SchemeOrganiserBasedInUkController
        .questionPage()
        .toString
    }

    "redirect to validationFailure if validating fails" in {
      reset(mockErsConnector)
      when(
        mockErsConnector.validateCsvFileData(any[List[UploadedSuccessfully]](), any[SchemeInfo]())(using any(), any())
      ).thenReturn(
        Future.successful(HttpResponse(BAD_REQUEST, ""))
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      =
        csvFileUploadController.validateCsv(mock[List[UploadedSuccessfully]], mock[SchemeInfo])(using authRequest, hc)
      status(result)         shouldBe SEE_OTHER
      result.futureValue.header
        .headers("Location") shouldBe controllers.routes.CsvFileUploadController.validationFailure().toString
    }

    "show error page if validating returns result other than OK and ACCEPTED" in {
      reset(mockErsConnector)
      when(
        mockErsConnector.validateCsvFileData(any[List[UploadedSuccessfully]](), any[SchemeInfo]())(using any(), any())
      ).thenReturn(
        Future.successful(HttpResponse(INTERNAL_SERVER_ERROR, ""))
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      =
        csvFileUploadController.validateCsv(mock[List[UploadedSuccessfully]], mock[SchemeInfo])(using authRequest, hc)
      status(result) shouldBe INTERNAL_SERVER_ERROR
    }

    "direct to ers errors page if connecting with validator is not successful" in {
      reset(mockErsConnector)
      when(
        mockErsConnector.validateCsvFileData(any[List[UploadedSuccessfully]](), any[SchemeInfo]())(using any(), any())
      ).thenReturn(
        Future.failed(new RuntimeException)
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      contentAsString(
        csvFileUploadController.validateCsv(mock[List[UploadedSuccessfully]], mock[SchemeInfo])(using authRequest, hc)
      ) shouldBe contentAsString(
        Future(csvFileUploadController.getGlobalErrorPage(using testFakeRequest, testMessages))
      )
    }
  }

  "calling checkFileNames" should {

    lazy val csvFileUploadController: CsvFileUploadController =
      new CsvFileUploadController(
        mockMCC,
        mockErsConnector,
        mockUpscanService,
        mockSessionService,
        mockAuditEvents,
        globalErrorView,
        upscanCsvFileUploadView,
        fileSizeLimitErrorView,
        fileUploadErrorsView,
        fileUploadProblemView,
        invalidMimeError,
        wrongCsvFileTypeView,
        testAuthAction
      ) {
        override lazy val allCsvFilesCacheRetryAmount: Int = 1
      }

    "redirect to validateCsv if file name check is successful" in {
      reset(mockErsConnector)

      val testUploadedSuccessfully         = new UploadedSuccessfully(
        "CSOP_OptionsGranted_V4.csv",
        "http://somedownloadlink.com/034099340",
        mimeType = Some("csv")
      )
      val testCsvCallbackData              = List[UploadedSuccessfully](testUploadedSuccessfully)
      val testCacheFileIds                 = List[UpscanIds](
        new UpscanIds(new UploadId(Random.nextString(10)), "file0", InProgress),
        new UpscanIds(new UploadId(Random.nextString(10)), "file1", InProgress),
        new UpscanIds(new UploadId(Random.nextString(10)), "file2", InProgress)
      )
      val testUpscanCsvFileList            = new UpscanCsvFilesList(testCacheFileIds)
      val mockSchemeInfo: SchemeInfo       = mock[SchemeInfo]
      val testRequestObject: RequestObject = mock[RequestObject]
      when(testRequestObject.taxYear).thenReturn(Some("2024/25"))
      when(testRequestObject.schemeType).thenReturn(Some("CSOP"))

      when(
        mockSessionService.fetch[UpscanCsvFilesList](eqTo(mockErsUtil.CSV_FILES_UPLOAD))(using any(), any())
      ) thenReturn Future.successful(testUpscanCsvFileList)

      when(
        mockSessionService.fetch[RequestObject](eqTo(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any())
      ) thenReturn Future.successful(testRequestObject)
      when(
        mockErsUtil.getPageElement(any(), any(), any(), any(), any())(using any())
      ) thenReturn "CSOP_OptionsGranted_V4.csv"
      when(
        mockErsConnector.validateCsvFileData(any[List[UploadedSuccessfully]](), any[SchemeInfo]())(using any(), any())
      ) thenReturn Future.successful(HttpResponse(OK, ""))

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController
        .checkFileNames(testCsvCallbackData, mockSchemeInfo)(using authRequest, hc)
      status(result)         shouldBe SEE_OTHER
      result.futureValue.header
        .headers("Location") shouldBe controllers.schemeOrganiser.routes.SchemeOrganiserBasedInUkController
        .questionPage()
        .toString
    }

    "redirect to validateCsv if file name check is successful for V7 CSV file" in {
      reset(mockErsConnector)

      val testUploadedSuccessfully         = new UploadedSuccessfully(
        "CSOP_OptionsGranted_V7.csv",
        "http://somedownloadlink.com/034099340",
        mimeType = Some("csv")
      )
      val testCsvCallbackData              = List[UploadedSuccessfully](testUploadedSuccessfully)
      val testCacheFileIds                 = List[UpscanIds](
        new UpscanIds(new UploadId(Random.nextString(10)), "file0", InProgress),
        new UpscanIds(new UploadId(Random.nextString(10)), "file1", InProgress),
        new UpscanIds(new UploadId(Random.nextString(10)), "file2", InProgress)
      )
      val testUpscanCsvFileList            = new UpscanCsvFilesList(testCacheFileIds)
      val mockSchemeInfo: SchemeInfo       = mock[SchemeInfo]
      val testRequestObject: RequestObject = mock[RequestObject]
      when(testRequestObject.taxYear).thenReturn(Some("2024/25"))
      when(testRequestObject.schemeType).thenReturn(Some("CSOP"))

      when(
        mockSessionService.fetch[UpscanCsvFilesList](eqTo(mockErsUtil.CSV_FILES_UPLOAD))(using any(), any())
      ) thenReturn Future.successful(testUpscanCsvFileList)

      when(
        mockSessionService.fetch[RequestObject](eqTo(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any())
      ) thenReturn Future.successful(testRequestObject)
      when(
        mockErsUtil.getPageElement(any(), any(), any(), any(), any())(using any())
      ) thenReturn "CSOP_OptionsGranted_V7.csv"
      when(
        mockErsConnector.validateCsvFileData(any[List[UploadedSuccessfully]](), any[SchemeInfo]())(using any(), any())
      ) thenReturn Future.successful(HttpResponse(OK, ""))

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController
        .checkFileNames(testCsvCallbackData, mockSchemeInfo)(using authRequest, hc)
      status(result)         shouldBe SEE_OTHER
      result.futureValue.header
        .headers("Location") shouldBe controllers.schemeOrganiser.routes.SchemeOrganiserBasedInUkController
        .questionPage()
        .toString
    }

    "redirect to validateCsv even when uploaded file name differs only by case" in {
      reset(mockErsConnector)

      val testUploadedSuccessfully   = new UploadedSuccessfully(
        "csop_optionsgranted_v4.CSV",
        "http://somedownloadlink.com/034099340",
        mimeType = Some("csv")
      )
      val testCsvCallbackData        = List[UploadedSuccessfully](testUploadedSuccessfully)
      val testCacheFileIds           = List[UpscanIds](
        new UpscanIds(new UploadId(Random.nextString(10)), "file0", InProgress)
      )
      val testUpscanCsvFileList      = new UpscanCsvFilesList(testCacheFileIds)
      val mockSchemeInfo: SchemeInfo = mock[SchemeInfo]

      val testRequestObject: RequestObject = mock[RequestObject]
      when(testRequestObject.taxYear).thenReturn(Some("2023/24"))
      when(testRequestObject.schemeType).thenReturn(Some("csop"))

      when(
        mockSessionService.fetch[UpscanCsvFilesList](eqTo(mockErsUtil.CSV_FILES_UPLOAD))(using any(), any())
      ) thenReturn Future.successful(testUpscanCsvFileList)

      when(
        mockSessionService.fetch[RequestObject](eqTo(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any())
      ) thenReturn Future.successful(testRequestObject)

      when(
        mockErsUtil.getPageElement(any(), any(), any(), any(), any())(using any())
      ) thenReturn "CSOP_OptionsGranted_V4.csv"

      when(
        mockErsConnector.validateCsvFileData(any[List[UploadedSuccessfully]](), any[SchemeInfo]())(using any(), any())
      ) thenReturn Future.successful(HttpResponse(OK, ""))

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController
        .checkFileNames(testCsvCallbackData, mockSchemeInfo)(using authRequest, hc)

      status(result)         shouldBe SEE_OTHER
      result.futureValue.header
        .headers("Location") shouldBe controllers.schemeOrganiser.routes.SchemeOrganiserBasedInUkController
        .questionPage()
        .toString
    }

    "return BAD_REQUEST with wrong CSV file type page when uploaded file name is incorrect" in {
      reset(mockErsConnector)

      val testUploadedSuccessfully   = new UploadedSuccessfully(
        "CSOP_OptionsExercised_V4",
        "http://somedownloadlink.com/034099340",
        mimeType = None
      )
      val testCsvCallbackData        = List[UploadedSuccessfully](testUploadedSuccessfully)
      val testCacheFileIds           = List[UpscanIds](
        new UpscanIds(new UploadId(Random.nextString(10)), "file0", InProgress),
        new UpscanIds(new UploadId(Random.nextString(10)), "file1", InProgress),
        new UpscanIds(new UploadId(Random.nextString(10)), "file2", InProgress)
      )
      val testUpscanCsvFileList      = new UpscanCsvFilesList(testCacheFileIds)
      val mockSchemeInfo: SchemeInfo = mock[SchemeInfo]
      when(mockSchemeInfo.schemeType).thenReturn("CSOP")
      when(mockSchemeInfo.schemeId).thenReturn("csop")

      val testRequestObject: RequestObject = mock[RequestObject]
      when(testRequestObject.getPageTitle(any())(using any()))
        .thenReturn("CSOP - Company Share Option Plan scheme - XA1100000000000 - 2014 to 2015")
      when(
        mockSessionService.fetch[UpscanCsvFilesList](eqTo(mockErsUtil.CSV_FILES_UPLOAD))(using any(), any())
      ) thenReturn Future.successful(testUpscanCsvFileList)
      when(testRequestObject.taxYear).thenReturn(Some("2014/15"))
      when(testRequestObject.schemeType).thenReturn(Some("CSOP"))

      when(
        mockSessionService.fetch[RequestObject](eqTo(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any())
      ) thenReturn Future.successful(testRequestObject)
      when(
        mockErsUtil.getPageElement(any(), any(), any(), any(), any())(using any())
      ) thenReturn "CSOP_OptionsGranted_V4.csv"

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController
        .checkFileNames(testCsvCallbackData, mockSchemeInfo)(using authRequest, hc)
      status(result) shouldBe BAD_REQUEST
      val pageContent = contentAsString(result)

      pageContent should include(testMessages("ers.wrong_csv_file_type.heading"))
      pageContent should include(testMessages("ers.wrong_csv_file_type.paragraph1"))
      pageContent should include("CSOP")
      pageContent should include("CSOP_OptionsGranted_V4.csv")
      pageContent should include(testMessages("ers.wrong_csv_file_type.tryAgain"))
    }

    "redirect to getGlobalErrorPage if checkFileNames throws an exception" in {
      val testUploadedSuccessfully   = new UploadedSuccessfully(
        "CSOP_OptionsExercised_V4",
        "http://somedownloadlink.com/034099340",
        mimeType = None
      )
      val testCsvCallbackData        = List[UploadedSuccessfully](testUploadedSuccessfully)
      val mockSchemeInfo: SchemeInfo = mock[SchemeInfo]

      when(
        mockSessionService.fetch[UpscanCsvFilesList](any())(using any(), any())
      ).thenReturn(
        Future.failed(new RuntimeException)
      )

      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))
      val result      = csvFileUploadController
        .checkFileNames(testCsvCallbackData, mockSchemeInfo)(using authRequest, hc)
      status(result)          shouldBe INTERNAL_SERVER_ERROR
      contentAsString(result) shouldBe contentAsString(
        Future(csvFileUploadController.getGlobalErrorPage(using testFakeRequest, testMessages))
      )
    }

    "show only incorrect files when one uploaded file is correct and one is incorrect" in {
      reset(mockErsConnector)

      val testCsvCallbackData = List(
        new UploadedSuccessfully("Wrong.csv", "http://test.com/1", mimeType = Some("text/csv")),
        new UploadedSuccessfully("CSOP_OptionsGranted_V4.csv", "http://test.com/2", mimeType = Some("text/csv"))
      )

      val testCacheFileIds = List(
        new UpscanIds(new UploadId(Random.nextString(10)), "file0", InProgress),
        new UpscanIds(new UploadId(Random.nextString(10)), "file1", InProgress)
      )

      val testUpscanCsvFileList = new UpscanCsvFilesList(testCacheFileIds)

      val mockSchemeInfo: SchemeInfo = mock[SchemeInfo]
      when(mockSchemeInfo.schemeId).thenReturn("csop")
      when(mockSchemeInfo.schemeType).thenReturn("CSOP")

      val testRequestObject: RequestObject = mock[RequestObject]
      when(testRequestObject.taxYear).thenReturn(Some("2014/15"))
      when(testRequestObject.schemeType).thenReturn(Some("CSOP"))

      when(testRequestObject.getPageTitle(any())(using any()))
        .thenReturn("CSOP - Company Share Option Plan scheme - XA1100000000000 - 2014 to 2015")

      when(
        mockSessionService.fetch[UpscanCsvFilesList](eqTo(mockErsUtil.CSV_FILES_UPLOAD))(using any(), any())
      ) thenReturn Future.successful(testUpscanCsvFileList)

      when(
        mockSessionService.fetch[RequestObject](eqTo(mockErsUtil.ERS_REQUEST_OBJECT))(using any(), any())
      ) thenReturn Future.successful(testRequestObject)

      when(
        mockErsUtil.getPageElement(any(), any(), eqTo("file0.file_name"), any(), any())(using any())
      ) thenReturn "CSOP_OptionsGranted_V4.csv"

      when(
        mockErsUtil.getPageElement(any(), any(), eqTo("file0.description"), any(), any())(using any())
      ) thenReturn "Options granted"

      when(
        mockErsUtil.getPageElement(any(), any(), eqTo("file1.file_name"), any(), any())(using any())
      ) thenReturn "CSOP_OptionsRCL_V4.csv"

      when(
        mockErsUtil.getPageElement(any(), any(), eqTo("file1.description"), any(), any())(using any())
      ) thenReturn "Options released"

      when(mockErsUtil.getFileNameSuffix(any(), any())) thenReturn ".file_name"
      val authRequest = buildRequestWithAuth(Fixtures.buildFakeRequestWithSessionIdCSOP("GET"))

      val result =
        csvFileUploadController.checkFileNames(testCsvCallbackData, mockSchemeInfo)(using authRequest, hc)

      status(result) shouldBe BAD_REQUEST

      val pageContent = contentAsString(result)

      pageContent should include("CSOP_OptionsRCL_V4.csv")
      pageContent should include("Options released")

      pageContent should include(testMessages("ers.wrong_csv_file_type.heading"))
      pageContent should include(testMessages("ers.wrong_csv_file_type.paragraph1"))
      pageContent should include(testMessages("ers.wrong_csv_file_type.tryAgain"))

      pageContent shouldNot include(testMessages("ers.wrong_csv_file_type.plural.heading"))
      pageContent shouldNot include(testMessages("ers.wrong_csv_file_type.plural.paragraph1"))
      pageContent shouldNot include(testMessages("ers.wrong_csv_file_type.plural.tryAgain"))
    }
  }

}
