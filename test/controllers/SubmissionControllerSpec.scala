/*
 * Copyright 2025 HM Revenue & Customs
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

import base.SpecBase
import org.mockito.ArgumentMatchers.{any, eq as eqTo}
import org.mockito.Mockito.*
import org.mockito.{ArgumentMatchers, Mockito}
import org.scalatest.EitherValues
import play.api.http.Status.{BAD_GATEWAY, BAD_REQUEST, CREATED, INTERNAL_SERVER_ERROR, NO_CONTENT, OK, UNAUTHORIZED}
import play.api.libs.json.{JsObject, JsValue, Json}
import play.api.test.FakeRequest
import play.api.test.Helpers.{CONTENT_TYPE, GET, JSON, POST, contentAsJson, status}
import uk.gov.hmrc.constructionindustryscheme.actions.AuthAction
import uk.gov.hmrc.constructionindustryscheme.config.AppConfig
import uk.gov.hmrc.constructionindustryscheme.controllers.SubmissionController
import uk.gov.hmrc.constructionindustryscheme.models.*
import uk.gov.hmrc.constructionindustryscheme.models.audit.XmlConversionResult
import uk.gov.hmrc.constructionindustryscheme.models.requests.*
import uk.gov.hmrc.constructionindustryscheme.models.response.ChrisPollResponse
import uk.gov.hmrc.constructionindustryscheme.repositories.StoredVerificationContext
import uk.gov.hmrc.constructionindustryscheme.services.{AuditService, SubmissionService}
import uk.gov.hmrc.constructionindustryscheme.utils.XmlValidator
import uk.gov.hmrc.http.{HeaderCarrier, UpstreamErrorResponse}
import uk.gov.hmrc.play.audit.http.connector.AuditResult
import uk.gov.hmrc.play.bootstrap.binders.RedirectUrl

import java.time.{Clock, Instant}
import javax.xml.validation.Schema
import scala.concurrent.Future
import scala.util.{Failure, Success}
import scala.xml.NodeSeq

final class SubmissionControllerSpec extends SpecBase with EitherValues {

  private val submissionId            = "sub-123"
  private val validJson: JsValue      = Json.obj(
    "utr"                   -> "1234567890",
    "aoReference"           -> "123/AB456",
    "monthYear"             -> "2025-05",
    "email"                 -> "test@test.com",
    "isAgent"               -> true,
    "isResubmission"        -> false,
    "clientTaxOfficeNumber" -> "123",
    "clientTaxOfficeRef"    -> "ABC456",
    "returnType"            -> "MonthlyNilReturn",
    "informationCorrect"    -> "yes",
    "inactivity"            -> "no"
  )
  private val monthlyReturnGatewayUrl = "http://chris.example/monthly-return-gateway"
  private val verificationGatewayUrl  = "http://chris.example/verification-gateway"

  val mockAuditService: AuditService = mock[AuditService]

  override def beforeEach(): Unit = {
    Mockito.reset(
      mockAuditService
    )
    when(mockAuditService.verificationRequestEvent(any(), any(), any(), any())(any()))
      .thenReturn(Future.successful(AuditResult.Success))
    when(mockAuditService.verificationResponseEvent(any())(any()))
      .thenReturn(Future.successful(AuditResult.Success))
    when(mockAuditService.monthlyReturnPollResponseEvent(any())(any()))
      .thenReturn(Future.successful(AuditResult.Success))
    when(mockAuditService.verificationPollResponseEvent(any())(any()))
      .thenReturn(Future.successful(AuditResult.Success))
    super.beforeEach()
  }

  val appConfig: AppConfig = mock[AppConfig]

  private def mkController(
    submissionService: SubmissionService,
    auth: AuthAction = fakeAuthAction(),
    xmlValidator: XmlValidator,
    appConfig: AppConfig = appConfig,
    clock: Clock = Clock.systemUTC()
  ): SubmissionController =
    new SubmissionController(
      auth,
      submissionService,
      mockAuditService,
      xmlValidator,
      cc,
      appConfig,
      clock
    )

  private def mockProcessInitialChrisAckSuccess(
    submissionService: SubmissionService
  ): Unit =
    when(
      submissionService.processInitialChrisAck(
        any[EmployerReference],
        any[String],
        any[String],
        any[String],
        any[Int],
        any[String],
        any[String],
        any[Instant],
        any[ChrisPollJourney],
        any[ChrisSubmissionContext],
        any[SubmissionResult],
        any[Boolean]
      )(any[HeaderCarrier])
    ).thenReturn(Future.successful(()))

  private def mockProcessInitialChrisAckFailure(
    submissionService: SubmissionService,
    ex: Throwable
  ): Unit =
    when(
      submissionService.processInitialChrisAck(
        any[EmployerReference],
        any[String],
        any[String],
        any[String],
        any[Int],
        any[String],
        any[String],
        any[Instant],
        any[ChrisPollJourney],
        any[ChrisSubmissionContext],
        any[SubmissionResult],
        any[Boolean]
      )(any[HeaderCarrier])
    ).thenReturn(Future.failed(ex))

  "submitToChris" - {
    "returns 200 with SUBMITTED when service returns SubmittedStatus" in {
      val submissionService = mock[SubmissionService]

      val xmlValidator = mock[XmlValidator]

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(mockAuditService.monthlyReturnResponseEvent(any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))

      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))
      mockProcessInitialChrisAckSuccess(submissionService)
      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[ChRISSubmission])
          val result  = mkSubmissionResult(SUBMITTED)
          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(request)

      status(result) mustBe OK
      val js = contentAsJson(result)
      (js \ "submissionId").as[String] mustBe submissionId

      verify(submissionService, times(1)).submitToChris(any[ChRISSubmission])(any[HeaderCarrier])
    }

    "returns 200 with SUBMITTED_NO_RECEIPT when service returns SubmittedNoReceiptStatus" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))
      mockProcessInitialChrisAckSuccess(submissionService)
      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[ChRISSubmission])
          val result  = mkSubmissionResult(SUBMITTED_NO_RECEIPT)
          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(request)

      status(result) mustBe OK
      val js = contentAsJson(result)
      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "SUBMITTED_NO_RECEIPT"

      verify(submissionService).submitToChris(any[ChRISSubmission])(any[HeaderCarrier])
    }

    "returns 202 with ACCEPTED when service returns AcceptedStatus" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))
      mockProcessInitialChrisAckSuccess(submissionService)
      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[ChRISSubmission])
          val result  = mkSubmissionResult(ACCEPTED)
          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(request)

      status(result) mustBe 202
      val js = contentAsJson(result)
      (js \ "status").as[String] mustBe "ACCEPTED"
      (js \ "responseEndPoint" \ "pollIntervalSeconds").as[Int] mustBe 15

      verify(submissionService).submitToChris(any[ChRISSubmission])(any[HeaderCarrier])
    }

    "returns 200 with DEPARTMENTAL_ERROR and error object when service returns DepartmentalErrorStatus" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      val err = GovTalkError("1234", "fatal", "boom")

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))
      mockProcessInitialChrisAckSuccess(submissionService)
      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[ChRISSubmission])
          val result  = mkSubmissionResult(DEPARTMENTAL_ERROR, Some(err))
          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(request)

      status(result) mustBe OK
      val js = contentAsJson(result)
      (js \ "status").as[String] mustBe "DEPARTMENTAL_ERROR"
      val e  = (js \ "error").as[JsObject]
      (e \ "number").as[String] mustBe "1234"
      (e \ "type").as[String] mustBe "fatal"
      (e \ "text").as[String].toLowerCase must include("boom")

      verify(submissionService).submitToChris(any[ChRISSubmission])(any[HeaderCarrier])
    }

    "returns 200 with STARTED when service returns StartedStatus" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      val err = GovTalkError("1001", "recoverable", "recoverable error from ChRIS")

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))

      when(mockAuditService.monthlyReturnResponseEvent(any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))

      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))

      mockProcessInitialChrisAckSuccess(submissionService)

      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[ChRISSubmission])

          Future.successful(
            mkSubmissionResult(STARTED, Some(err)).copy(
              meta = mkMeta(
                corrId = payload.correlationId,
                ts = Some("2026-04-02T10:15:30Z"),
                err = Some(err)
              )
            )
          )
        }

      val result = controller.submitToChris(submissionId)(
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)
      )

      status(result) mustBe OK

      val js = contentAsJson(result)

      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "STARTED"
      (js \ "correlationId").as[String] must not be empty
      (js \ "gatewayTimestamp").as[String] mustBe "2026-04-02T10:15:30Z"
      (js \ "error" \ "number").as[String] mustBe "1001"
      (js \ "error" \ "type").as[String] mustBe "recoverable"
      (js \ "error" \ "text").as[String] mustBe "recoverable error from ChRIS"
    }

    "returns 200 with FATAL_ERROR when service returns FatalErrorStatus" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      val err = GovTalkError("9999", "fatal", "fatal error from ChRIS")

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))

      when(mockAuditService.monthlyReturnResponseEvent(any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))

      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))

      mockProcessInitialChrisAckSuccess(submissionService)

      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[ChRISSubmission])

          Future.successful(
            mkSubmissionResult(FATAL_ERROR, Some(err)).copy(
              meta = mkMeta(
                corrId = payload.correlationId,
                ts = Some("2026-04-02T10:15:30Z"),
                err = Some(err)
              )
            )
          )
        }

      val result = controller.submitToChris(submissionId)(
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)
      )

      status(result) mustBe OK

      val js = contentAsJson(result)
      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "FATAL_ERROR"
      (js \ "error" \ "number").as[String] mustBe "9999"
      (js \ "error" \ "type").as[String] mustBe "fatal"
      (js \ "error" \ "text").as[String] mustBe "fatal error from ChRIS"
    }

    "returns 400 when request JSON is invalid" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(xmlValidator.validate(any[NodeSeq], any[Schema])).thenReturn(Success(()))

      val badJson = Json.obj("utr" -> 123)

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
        .withBody(badJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(req)

      status(result) mustBe BAD_REQUEST
      (contentAsJson(result) \ "message").isDefined mustBe true

      verifyNoInteractions(mockAuditService)
      verifyNoInteractions(submissionService)
    }

    "returns 200 OK with SUBMITTED when ChRIS submit fails but failure is recoverable" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      when(appConfig.chrisGatewayUrl).thenReturn("http://chris.example/gateway")

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))
      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenReturn(Future.failed(new RuntimeException("boom")))
      when(
        submissionService.processInitialChrisFailure(
          any[EmployerReference],
          any[String],
          any[String],
          any[String],
          any[ChrisPollJourney],
          any[Option[StoredVerificationContext]],
          any[Option[GovTalkError]],
          any[SubmissionStatus],
          any[Boolean]
        )(any[HeaderCarrier])
      ).thenReturn(Future.successful(()))

      val req =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(req)

      status(result) mustBe OK

      val js = contentAsJson(result)

      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "STARTED"

      verify(submissionService, times(1))
        .submitToChris(any[ChRISSubmission])(any[HeaderCarrier])
    }

    "returns 200 OK with STARTED and ServerError govTalkErrorStatus when ChRIS submit fails with a 5xx UpstreamErrorResponse" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      when(appConfig.chrisGatewayUrl).thenReturn("http://chris.example/gateway")

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(xmlValidator.validate(any(), any()))
        .thenReturn(Success(()))
      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenReturn(Future.failed(UpstreamErrorResponse("ChRIS unavailable", 503, 503)))
      when(
        submissionService.processInitialChrisFailure(
          any[EmployerReference],
          any[String],
          any[String],
          any[String],
          any[ChrisPollJourney],
          any[Option[StoredVerificationContext]],
          any[Option[GovTalkError]],
          any[SubmissionStatus],
          any[Boolean]
        )(any[HeaderCarrier])
      ).thenReturn(Future.successful(()))

      val req =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(req)

      status(result) mustBe OK

      val js = contentAsJson(result)
      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "STARTED"
      (js \ "govTalkErrorStatus" \ "kind").as[String] mustBe "ServerError"
      (js \ "govTalkErrorStatus" \ "httpStatus").as[Int] mustBe 503

      verify(submissionService, times(1))
        .submitToChris(any[ChRISSubmission])(any[HeaderCarrier])
    }

    "returns 422, does not call ChRIS and leaves it STARTED if xmlValidator.validate fails" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(xmlValidator.validate(any(), any())).thenReturn(Failure(new Exception("invalid!")))

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
        .withBody(validJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(req)

      status(result) mustBe 422
      val js = contentAsJson(result)
      (js \ "code").as[String] mustBe "SCHEMA_VALIDATION_FAILED"
      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "correlationId").asOpt[String] must not be empty

      verify(submissionService, never()).submitToChris(any[ChRISSubmission])(any[HeaderCarrier])
      verifyNoInteractions(submissionService)
    }

    "returns 500 InternalServerError when GovTalk initialisation/update fails in recoverable ChRIS failure flow" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      when(appConfig.chrisGatewayUrl).thenReturn("http://chris.example/gateway")

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))

      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenReturn(Future.failed(new RuntimeException("boom")))

      when(
        submissionService.processInitialChrisFailure(
          any[EmployerReference],
          any[String],
          any[String],
          any[String],
          any[ChrisPollJourney],
          any[Option[StoredVerificationContext]],
          any[Option[GovTalkError]],
          any[SubmissionStatus],
          any[Boolean]
        )(any[HeaderCarrier])
      ).thenReturn(Future.failed(new RuntimeException("govtalk failure")))

      val req =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(req)

      status(result) mustBe INTERNAL_SERVER_ERROR
      val js = contentAsJson(result)
      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "FATAL_ERROR"
      (js \ "error" \ "text").as[String] mustBe "GovTalk status already exists"
    }

    "returns 502 BadGateway when handling initial ChRIS response fails" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      when(appConfig.chrisGatewayUrl).thenReturn("http://chris.example/gateway")

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(mockAuditService.monthlyReturnResponseEvent(any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))

      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))

      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[ChRISSubmission])
          val result  = mkSubmissionResult(ACCEPTED)
          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      mockProcessInitialChrisAckFailure(
        submissionService,
        new RuntimeException("verification ack persistence failed")
      )

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(request)

      status(result) mustBe BAD_GATEWAY

      val js = contentAsJson(result)
      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "FATAL_ERROR"
      (js \ "error" \ "text").as[String] must include("ack persistence failed")

      verify(submissionService).submitToChris(any[ChRISSubmission])(any[HeaderCarrier])
    }

    "uses monthly return ChRIS gateway URL when processing initial ack" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      when(appConfig.chrisGatewayUrl).thenReturn(monthlyReturnGatewayUrl)

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))

      when(mockAuditService.monthlyReturnResponseEvent(any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))

      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))

      when(
        submissionService.processInitialChrisAck(
          any[EmployerReference],
          any[String],
          any[String],
          any[String],
          any[Int],
          any[String],
          any[String],
          any[Instant],
          any[ChrisPollJourney],
          any[ChrisSubmissionContext],
          any[SubmissionResult],
          any[Boolean]
        )(any[HeaderCarrier])
      ).thenReturn(Future.successful(()))

      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[ChRISSubmission])
          val result  = mkSubmissionResult(SUBMITTED)

          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(validJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(request)

      status(result) mustBe OK

      verify(submissionService, times(1))
        .processInitialChrisAck(
          eqTo(EmployerReference("123", "ABC456")),
          eqTo(submissionId),
          any[String],
          any[String],
          any[Int],
          any[String],
          eqTo(monthlyReturnGatewayUrl),
          any[Instant],
          eqTo(ChrisPollJourney.MonthlyReturn),
          any[MonthlyReturnSubmissionContext],
          any[SubmissionResult],
          eqTo(false)
        )(any[HeaderCarrier])
    }

    "uses monthlyReturnRequest/Response audit events for a standard monthly return" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))
      when(mockAuditService.monthlyReturnResponseEvent(any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))

      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))
      mockProcessInitialChrisAckSuccess(submissionService)
      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[ChRISSubmission])
          val result  = mkSubmissionResult(SUBMITTED)
          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val standardReturnJson = validJson.as[JsObject] ++ Json.obj(
        "returnType" -> "MonthlyStandardReturn",
        "standard"   -> Json.obj(
          "subcontractors" -> Json.arr(
            Json.obj(
              "subcontractorType" -> "company",
              "tradingName"       -> "Test Co Ltd",
              "utr"               -> "1234567890"
            )
          ),
          "declarations"   -> Json.obj(
            "employmentStatus" -> "yes",
            "verification"     -> "yes"
          )
        )
      )
      val request            =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(standardReturnJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(request)

      status(result) mustBe OK

      verify(mockAuditService, times(1)).monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any())
      verify(mockAuditService, times(1)).monthlyReturnResponseEvent(any(), any())(any())
    }

    "passes isResubmission true when ChRIS submit fails during a resubmission" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      when(appConfig.chrisGatewayUrl).thenReturn("http://chris.example/gateway")

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(mockAuditService.monthlyReturnRequestEvent(any(), any(), any(), any(), any())(any()))
        .thenReturn(Future.successful(AuditResult.Success))

      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Success(()))

      when(submissionService.submitToChris(any[ChRISSubmission])(any[HeaderCarrier]))
        .thenReturn(Future.failed(UpstreamErrorResponse("ChRIS unavailable", 503, 503)))

      when(
        submissionService.processInitialChrisFailure(
          any[EmployerReference],
          any[String],
          any[String],
          any[String],
          any[ChrisPollJourney],
          any[Option[StoredVerificationContext]],
          any[Option[GovTalkError]],
          any[SubmissionStatus],
          any[Boolean]
        )(any[HeaderCarrier])
      ).thenReturn(Future.successful(()))

      val resubmissionJson =
        validJson.as[JsObject] ++ Json.obj(
          "isResubmission" -> true
        )

      val req =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-to-chris")
          .withBody(resubmissionJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitToChris(submissionId)(req)

      status(result) mustBe OK

      val js = contentAsJson(result)

      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "STARTED"
      (js \ "govTalkErrorStatus" \ "kind").as[String] mustBe "ServerError"
      (js \ "govTalkErrorStatus" \ "httpStatus").as[Int] mustBe 503

      verify(submissionService, times(1))
        .processInitialChrisFailure(
          eqTo(EmployerReference("123", "ABC456")),
          eqTo(submissionId),
          any[String],
          eqTo("http://chris.example/gateway"),
          eqTo(ChrisPollJourney.MonthlyReturn),
          eqTo(None),
          eqTo(None),
          eqTo(STARTED),
          eqTo(true)
        )(any[HeaderCarrier])
    }
  }

  "createSubmission" - {

    val validCreateJson = Json.obj(
      "instanceId" -> "123",
      "taxYear"    -> 2024,
      "taxMonth"   -> 4,
      "amendment"  -> "N"
    )

    "returns 201 with submissionId when service returns id" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(submissionService.createSubmission(any[CreateSubmissionRequest])(any[HeaderCarrier]))
        .thenReturn(Future.successful("sub-999"))

      val req = FakeRequest(POST, "/cis/submissions/create-and-track")
        .withBody(validCreateJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.createSubmission(req)

      status(result) mustBe CREATED
      (contentAsJson(result) \ "submissionId").as[String] mustBe "sub-999"

      verify(submissionService).createSubmission(any[CreateSubmissionRequest])(any[HeaderCarrier])
    }

    "returns 400 when JSON is invalid" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      val bad = Json.obj("taxYear" -> 2024)

      val req = FakeRequest(POST, "/cis/submissions/create-and-track")
        .withBody(bad)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.createSubmission(req)

      status(result) mustBe BAD_REQUEST
      contentAsJson(result).toString must include("obj.instanceId")
      verifyNoInteractions(submissionService)
    }

    "returns 502 when service fails" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(submissionService.createSubmission(any[CreateSubmissionRequest])(any[HeaderCarrier]))
        .thenReturn(Future.failed(new RuntimeException("formp down")))

      val req = FakeRequest(POST, "/cis/submissions/create-and-track")
        .withBody(validCreateJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.createSubmission(req)

      status(result) mustBe BAD_GATEWAY
      (contentAsJson(result) \ "message").as[String] mustBe "create-submission-failed"
    }

    "returns 401 when unauthorised" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        auth = rejectingAuthAction,
        xmlValidator = xmlValidator
      )

      val req = FakeRequest(POST, "/cis/submissions/create-and-track")
        .withBody(validCreateJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.createSubmission(req)

      status(result) mustBe UNAUTHORIZED
      verifyNoInteractions(submissionService)
    }
  }

  "updateSubmission" - {

    val minimalUpdateJson = Json.obj(
      "instanceId"        -> "123",
      "taxYear"           -> 2024,
      "taxMonth"          -> 4,
      "amendment"         -> "N",
      "submittableStatus" -> "REJECTED"
    )

    "returns 204 NoContent when service updates ok" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(submissionService.updateSubmission(any[UpdateSubmissionRequest])(any[HeaderCarrier]))
        .thenReturn(Future.unit)

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/update")
        .withBody(minimalUpdateJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.updateSubmission(submissionId)(req)

      status(result) mustBe NO_CONTENT
      verify(submissionService).updateSubmission(any[UpdateSubmissionRequest])(any[HeaderCarrier])
    }

    "returns 400 when JSON is invalid" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      val bad = Json.obj("instanceId" -> "123")

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/update")
        .withBody(bad)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.updateSubmission(submissionId)(req)

      status(result) mustBe BAD_REQUEST
      verifyNoInteractions(submissionService)
    }

    "returns 502 BadGateway when formp-proxy responds with a 4xx" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(submissionService.updateSubmission(any[UpdateSubmissionRequest])(any[HeaderCarrier]))
        .thenReturn(Future.failed(UpstreamErrorResponse("No MONTHLY_RETURN", 404)))

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/update")
        .withBody(minimalUpdateJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.updateSubmission(submissionId)(req)

      status(result) mustBe BAD_GATEWAY
      val js = contentAsJson(result)
      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "message").as[String] mustBe "update-submission-failed"
    }

    "returns 502 BadGateway when service fails" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(submissionService.updateSubmission(any[UpdateSubmissionRequest])(any[HeaderCarrier]))
        .thenReturn(Future.failed(new RuntimeException("formp update failed")))

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/update")
        .withBody(minimalUpdateJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.updateSubmission(submissionId)(req)

      status(result) mustBe BAD_GATEWAY
      val js = contentAsJson(result)
      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "message").as[String] mustBe "update-submission-failed"
    }

    "returns 401 when unauthorised" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        auth = rejectingAuthAction,
        xmlValidator = xmlValidator
      )

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/update")
        .withBody(minimalUpdateJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.updateSubmission(submissionId)(req)

      status(result) mustBe UNAUTHORIZED
      verifyNoInteractions(submissionService)
    }
  }

  "resetGovTalk" - {

    val validResetJson = Json.obj(
      "userIdentifier"    -> "123",
      "formResultID"      -> "sub-123",
      "oldProtocolStatus" -> "dataRequest",
      "gatewayURL"        -> "http://localhost:6997/submission/ChRIS/CISR/Filing/sync/CIS300MR"
    )

    "returns 204 NoContent when service resets ok" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(submissionService = submissionService, xmlValidator = xmlValidator)

      when(submissionService.resetGovTalkStatus(any[ResetGovTalkStatusRequest])(any[HeaderCarrier]))
        .thenReturn(Future.unit)

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/reset-govtalk")
        .withBody(validResetJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.resetGovTalk(submissionId)(req)

      status(result) mustBe NO_CONTENT
      verify(submissionService).resetGovTalkStatus(any[ResetGovTalkStatusRequest])(any[HeaderCarrier])
    }

    "returns 400 when JSON is invalid" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(submissionService = submissionService, xmlValidator = xmlValidator)

      val bad = Json.obj("userIdentifier" -> "123")

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/reset-govtalk")
        .withBody(bad)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.resetGovTalk(submissionId)(req)

      status(result) mustBe BAD_REQUEST
      verifyNoInteractions(submissionService)
    }

    "returns 502 BadGateway when service fails" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(submissionService = submissionService, xmlValidator = xmlValidator)

      when(submissionService.resetGovTalkStatus(any[ResetGovTalkStatusRequest])(any[HeaderCarrier]))
        .thenReturn(Future.failed(new RuntimeException("formp reset failed")))

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/reset-govtalk")
        .withBody(validResetJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.resetGovTalk(submissionId)(req)

      status(result) mustBe BAD_GATEWAY
      val js = contentAsJson(result)
      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "message").as[String] mustBe "reset-govtalk-failed"
    }

    "returns 401 when unauthorised" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        =
        mkController(submissionService = submissionService, auth = rejectingAuthAction, xmlValidator = xmlValidator)

      val req = FakeRequest(POST, s"/cis/submissions/$submissionId/reset-govtalk")
        .withBody(validResetJson)
        .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.resetGovTalk(submissionId)(req)

      status(result) mustBe UNAUTHORIZED
      verifyNoInteractions(submissionService)
    }
  }

  "pollSubmission" - {

    "override polling url is true" - {

      "returns 200 with ACCEPTED status and override pollUrl when service returns ACCEPTED with pollUrl" in {
        val submissionService = mock[SubmissionService]
        val config            = mock[AppConfig]
        val xmlValidator      = mock[XmlValidator]

        when(config.chrisHost).thenReturn(Seq("chris.test"))
        when(config.useOverridePollResponseEndPoint).thenReturn(true)
        when(config.overridePollResponseEndPoint).thenReturn("override.chris.test")

        val controller = mkController(
          submissionService = submissionService,
          appConfig = config,
          xmlValidator = xmlValidator
        )

        val pollUrl         = "http://chris.test/poll"
        val overridePollUrl = "https://override.chris.test/poll"

        when(
          submissionService.pollSubmissionAndUpdateGovTalkStatus(
            eqTo(submissionId),
            eqTo(overridePollUrl),
            eqTo(ChrisPollJourney.MonthlyReturn)
          )(any[HeaderCarrier])
        ).thenReturn(
          Future.successful(
            ChrisPollResponse(
              status = ACCEPTED,
              correlationId = "corr-123",
              pollUrl = Some(overridePollUrl),
              pollInterval = Some(10),
              error = None,
              irMarkReceived = None,
              lastMessageDate = None,
              acceptedTime = None
            )
          )
        )

        val req = FakeRequest(GET, s"/cis/submissions/$submissionId/poll?pollUrl=$pollUrl")

        val result = controller.pollSubmission(RedirectUrl(pollUrl), submissionId)(req)

        status(result) mustBe OK
        val js = contentAsJson(result)
        (js \ "status").as[String] mustBe "ACCEPTED"
        (js \ "pollUrl").as[String] mustBe overridePollUrl
        (js \ "intervalSeconds").as[Int] mustBe 10

        verify(submissionService)
          .pollSubmissionAndUpdateGovTalkStatus(
            eqTo(submissionId),
            eqTo(overridePollUrl),
            eqTo(ChrisPollJourney.MonthlyReturn)
          )(any[HeaderCarrier])
      }
    }

    "returns 200 with SUBMITTED status when service returns SUBMITTED" in {
      val submissionService = mock[SubmissionService]
      val config            = mock[AppConfig]
      val xmlValidator      = mock[XmlValidator]

      when(config.chrisHost).thenReturn(Seq("chris.test"))
      when(config.useOverridePollResponseEndPoint).thenReturn(false)

      val controller = mkController(
        submissionService = submissionService,
        appConfig = config,
        xmlValidator = xmlValidator
      )

      val pollUrl = "http://chris.test/poll"

      when(
        submissionService.pollSubmissionAndUpdateGovTalkStatus(
          eqTo(submissionId),
          eqTo(pollUrl),
          eqTo(ChrisPollJourney.MonthlyReturn)
        )(any[HeaderCarrier])
      ).thenReturn(
        Future.successful(
          ChrisPollResponse(
            status = SUBMITTED,
            correlationId = "corr-123",
            pollUrl = None,
            pollInterval = None,
            error = None,
            irMarkReceived = None,
            lastMessageDate = None,
            acceptedTime = None
          )
        )
      )

      val req = FakeRequest(GET, s"/cis/submissions/$submissionId/poll?pollUrl=$pollUrl")

      val result = controller.pollSubmission(RedirectUrl(pollUrl), submissionId)(req)

      status(result) mustBe OK
      val js = contentAsJson(result)
      (js \ "status").as[String] mustBe "SUBMITTED"
      (js \ "pollUrl").asOpt[String] mustBe None
      (js \ "intervalSeconds").asOpt[Int] mustBe None
    }

    "audit event" - {

      def mkPollController(status: SubmissionStatus) = {
        val submissionService = mock[SubmissionService]
        val config            = mock[AppConfig]
        val xmlValidator      = mock[XmlValidator]

        when(config.chrisHost).thenReturn(Seq("chris.test"))
        when(config.useOverridePollResponseEndPoint).thenReturn(false)

        val controller = mkController(
          submissionService = submissionService,
          appConfig = config,
          xmlValidator = xmlValidator
        )

        val pollUrl = "http://chris.test/poll"

        when(
          submissionService.pollSubmissionAndUpdateGovTalkStatus(
            eqTo(submissionId),
            eqTo(pollUrl),
            eqTo(ChrisPollJourney.MonthlyReturn)
          )(any[HeaderCarrier])
        ).thenReturn(
          Future.successful(
            ChrisPollResponse(
              status = status,
              correlationId = "corr-123",
              pollUrl = None,
              pollInterval = None,
              error = None,
              irMarkReceived = None,
              lastMessageDate = None,
              acceptedTime = None
            )
          )
        )

        (controller, pollUrl)
      }

      Seq(SUBMITTED, SUBMITTED_NO_RECEIPT, DEPARTMENTAL_ERROR, FATAL_ERROR).foreach { terminalStatus =>
        s"sends MonthlyReturnPollResponse audit event for terminal status $terminalStatus" in {
          val (controller, pollUrl) = mkPollController(terminalStatus)

          val req    = FakeRequest(GET, s"/cis/submissions/$submissionId/poll?pollUrl=$pollUrl")
          val result = controller.pollSubmission(RedirectUrl(pollUrl), submissionId)(req)

          status(result) mustBe OK
          verify(mockAuditService).monthlyReturnPollResponseEvent(any())(any())
        }
      }

      "does not send MonthlyReturnPollResponse audit event for non-terminal status ACCEPTED" in {
        val (controller, pollUrl) = mkPollController(ACCEPTED)

        val req    = FakeRequest(GET, s"/cis/submissions/$submissionId/poll?pollUrl=$pollUrl")
        val result = controller.pollSubmission(RedirectUrl(pollUrl), submissionId)(req)

        status(result) mustBe OK
        verify(mockAuditService, never()).monthlyReturnPollResponseEvent(any())(any())
      }

      "does not send MonthlyReturnPollResponse audit event for non-terminal status STARTED" in {
        val (controller, pollUrl) = mkPollController(STARTED)

        val req    = FakeRequest(GET, s"/cis/submissions/$submissionId/poll?pollUrl=$pollUrl")
        val result = controller.pollSubmission(RedirectUrl(pollUrl), submissionId)(req)

        status(result) mustBe OK
        verify(mockAuditService, never()).monthlyReturnPollResponseEvent(any())(any())
      }
    }

    "returns 400 when pollUrl host is not allowed" in {
      val submissionService = mock[SubmissionService]
      val config            = mock[AppConfig]
      val xmlValidator      = mock[XmlValidator]

      when(config.chrisHost).thenReturn(Seq("chris.test"))

      val controller = mkController(
        submissionService = submissionService,
        appConfig = config,
        xmlValidator = xmlValidator
      )

      val req = FakeRequest(GET, s"/cis/submissions/$submissionId/poll?pollUrl=http://bad.host/poll")

      val result = controller.pollSubmission(RedirectUrl("http://bad.host/poll"), submissionId)(req)

      status(result) mustBe BAD_REQUEST
      (contentAsJson(result) \ "error").as[String] mustBe "pollUrl does not have the right host"

      verifyNoInteractions(submissionService)
    }

    "returns 401 when unauthorised" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        auth = rejectingAuthAction,
        xmlValidator = xmlValidator
      )

      val pollUrl = "http://chris.test/poll"

      val req = FakeRequest(GET, s"/cis/submissions/$submissionId/poll?pollUrl=$pollUrl")

      val result = controller.pollSubmission(RedirectUrl(pollUrl), submissionId)(req)

      status(result) mustBe UNAUTHORIZED
      verifyNoInteractions(submissionService)
    }
  }

  "createMonthlyNilReturnRequestJson" - {

    trait TestableMonthlyNilReturnService {
      def convertXmlToJson(xml: String): XmlConversionResult
      def createMonthlyNilReturnRequestJson(payload: ChRISSubmission): JsValue
    }

    "return correct JSON for successful conversion" in {
      val service: TestableMonthlyNilReturnService = new TestableMonthlyNilReturnService {
        def convertXmlToJson(xml: String): XmlConversionResult =
          XmlConversionResult(true, Some(Json.obj("ok" -> true)), None)

        def createMonthlyNilReturnRequestJson(payload: ChRISSubmission): JsValue =
          convertXmlToJson(payload.envelope.toString) match {
            case XmlConversionResult(true, Some(json), _)   => json
            case XmlConversionResult(false, _, Some(error)) => Json.obj("error" -> error)
            case _                                          => Json.obj("error" -> "unexpected conversion failure")
          }
      }
      val payload                                  = ChRISSubmission(<xml></xml>, "corr-1", "irmark-1", <xml></xml>)
      val result                                   = service.createMonthlyNilReturnRequestJson(payload)
      result mustBe Json.obj("ok" -> true)
    }
    "return error JSON when XML conversion fails" in {
      val service: TestableMonthlyNilReturnService = new TestableMonthlyNilReturnService {
        def convertXmlToJson(xml: String): XmlConversionResult =
          XmlConversionResult(false, None, Some("Invalid XML"))

        def createMonthlyNilReturnRequestJson(payload: ChRISSubmission): JsValue =
          convertXmlToJson(payload.envelope.toString) match {
            case XmlConversionResult(true, Some(json), _)   => json
            case XmlConversionResult(false, _, Some(error)) => Json.obj("error" -> error)
            case _                                          => Json.obj("error" -> "unexpected conversion failure")
          }
      }
      val payload                                  = ChRISSubmission(<xml>bad</xml>, "corr-2", "irmark-2", <xml></xml>)
      val result                                   = service.createMonthlyNilReturnRequestJson(payload)
      result mustBe Json.obj("error" -> "Invalid XML")
    }
    "return unexpected conversion failure when neither json nor error provided" in {
      val service: TestableMonthlyNilReturnService = new TestableMonthlyNilReturnService {
        def convertXmlToJson(xml: String): XmlConversionResult =
          XmlConversionResult(false, None, None)

        def createMonthlyNilReturnRequestJson(payload: ChRISSubmission): JsValue =
          convertXmlToJson(payload.envelope.toString) match {
            case XmlConversionResult(true, Some(json), _)   => json
            case XmlConversionResult(false, _, Some(error)) => Json.obj("error" -> error)
            case _                                          => Json.obj("error" -> "unexpected conversion failure")
          }
      }
      val payload                                  = ChRISSubmission(<xml>weird</xml>, "corr-3", "irmark-3", <xml></xml>)
      val result                                   = service.createMonthlyNilReturnRequestJson(payload)
      result mustBe Json.obj("error" -> "unexpected conversion failure")
    }
  }

  "createMonthlyNilReturnResponseJson" - {

    trait TestableMonthlyNilResponseService {
      def convertXmlToJson(xml: String): XmlConversionResult
      def createMonthlyNilReturnResponseJson(res: SubmissionResult): JsValue
    }

    val govTalkMeta = GovTalkMeta(
      qualifier = "response",
      function = "submit",
      className = "CIS300MR",
      correlationId = "correlationId",
      gatewayTimestamp = Some("gatewayTimestamp"),
      responseEndPoint = ResponseEndPoint("/poll", 100),
      error = None
    )
    val res         = SubmissionResult(SUBMITTED, "rawXml", govTalkMeta)

    "return correct JSON for successful conversion" in {
      val service: TestableMonthlyNilResponseService = new TestableMonthlyNilResponseService {
        def convertXmlToJson(xml: String): XmlConversionResult =
          XmlConversionResult(true, Some(Json.obj("ok" -> true)), None)

        def createMonthlyNilReturnResponseJson(res: SubmissionResult): JsValue =
          convertXmlToJson(res.rawXml) match {
            case XmlConversionResult(true, Some(json), _) => json
            case _                                        => Json.toJson(res.rawXml)
          }
      }
      val result                                     = service.createMonthlyNilReturnResponseJson(res)
      result mustBe Json.obj("ok" -> true)
    }
    "return error JSON when XML conversion fails" in {
      val service: TestableMonthlyNilResponseService = new TestableMonthlyNilResponseService {
        def convertXmlToJson(xml: String): XmlConversionResult =
          XmlConversionResult(false, None, Some("Invalid XML"))

        def createMonthlyNilReturnResponseJson(res: SubmissionResult): JsValue =
          convertXmlToJson(res.rawXml) match {
            case XmlConversionResult(true, Some(json), _) => json
            case _                                        => Json.toJson(res.rawXml)
          }
      }

      val result = service.createMonthlyNilReturnResponseJson(res)
      result mustBe Json.toJson(res.rawXml)
    }
  }

  "sendSuccessfulEmail" - {

    "returns 202 when service succeeds" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      val body = Json.obj(
        "email"    -> "test@test.com",
        "month"    -> "September",
        "year"     -> "2025",
        "language" -> "en"
      )

      when(submissionService.sendSuccessfulEmail(any[String], any[SendSuccessEmailRequest])(any[HeaderCarrier]))
        .thenReturn(Future.successful(()))

      val req =
        FakeRequest(POST, s"/cis/submissions/$submissionId/send-success-email")
          .withBody(body)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.sendSuccessfulEmail(submissionId)(req)

      status(result) mustBe 202

      verify(submissionService, times(1)).sendSuccessfulEmail(any[String], any[SendSuccessEmailRequest])(
        any[HeaderCarrier]
      )
    }

    "returns 400 when request JSON is invalid" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      val badJson = Json.obj("email" -> "test@test.com")

      val req =
        FakeRequest(POST, s"/cis/submissions/$submissionId/send-success-email")
          .withBody(badJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.sendSuccessfulEmail(submissionId)(req)

      status(result) mustBe BAD_REQUEST
      verifyNoInteractions(submissionService)
    }

    "returns 502 when service fails" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]
      val controller        = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      val body = Json.obj(
        "email"    -> "test@test.com",
        "month"    -> "September",
        "year"     -> "2025",
        "language" -> "en"
      )

      when(submissionService.sendSuccessfulEmail(any[String], any[SendSuccessEmailRequest])(any[HeaderCarrier]))
        .thenReturn(Future.failed(new RuntimeException("boom")))

      val req =
        FakeRequest(POST, s"/cis/submissions/$submissionId/send-success-email")
          .withBody(body)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.sendSuccessfulEmail(submissionId)(req)

      status(result) mustBe BAD_GATEWAY
      (contentAsJson(result) \ "message").as[String] mustBe "send-success-email-failed"
    }
  }

  "submitVerificationToChris" - {

    val validVerificationJson: JsValue = Json.obj(
      "instanceId"                   -> "id-1",
      "isAgent"                      -> true,
      "clientTaxOfficeNumber"        -> "999",
      "clientTaxOfficeRef"           -> "XYZ123",
      "contractorUTR"                -> "1234567890",
      "contractorAORef"              -> "123/AB456",
      "verificationBatchId"          -> "batch-1",
      "verificationBatchResourceRef" -> "5",
      "emailRecipient"               -> "test@test.com",
      "isResubmission"               -> false,
      "subcontractors"               -> Json.arr(
        Json.obj(
          "subcontractorId"        -> 1L,
          "subbieResourceRef"      -> 13L,
          "firstName"              -> "John",
          "secondName"             -> "Q",
          "surname"                -> "Smith",
          "tradingName"            -> "ACME",
          "utr"                    -> "1111111111",
          "nino"                   -> "AA123456A",
          "crn"                    -> "AC012345",
          "partnerUtr"             -> "5860920998",
          "partnershipTradingName" -> "ACME trading",
          "subcontractorType"      -> "soletrader",
          "addressLine1"           -> "Line 1",
          "addressLine2"           -> "Line 2",
          "addressLine3"           -> "Line 3",
          "addressLine4"           -> "Line 4",
          "country"                -> "UK",
          "postcode"               -> "NE1 1AA",
          "worksReferenceNumber"   -> "WRN123"
        )
      ),
      "verifications"                -> Json.arr(
        Json.obj(
          "subcontractorName"       -> "John Smith",
          "verificationResourceRef" -> "13",
          "proceedVerification"     -> true
        )
      )
    )

    when(appConfig.chrisVerificationGatewayUrl).thenReturn(verificationGatewayUrl)

    "returns 200 with SUBMITTED when service returns SubmittedStatus" in {
      val submissionService  = mock[SubmissionService]
      val xmlValidator       = mock[XmlValidator]
      val verificationSchema = mock[Schema]

      when(appConfig.cisVerificationSchema).thenReturn(verificationSchema)

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(xmlValidator.validate(any[NodeSeq], eqTo(verificationSchema)))
        .thenReturn(Success(()))

      mockProcessInitialChrisAckSuccess(submissionService)

      when(submissionService.submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[CisVerificationSubmission])
          val result  = mkSubmissionResult(SUBMITTED)

          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-verification-to-chris")
          .withBody(validVerificationJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitVerificationToChris(submissionId)(request)

      status(result) mustBe OK

      val js = contentAsJson(result)

      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "SUBMITTED"
      (js \ "correlationId").as[String]     must not be empty
      (js \ "hmrcMarkGenerated").as[String] must not be empty

      verify(xmlValidator).validate(any[NodeSeq], eqTo(verificationSchema))
      verify(submissionService, times(1))
        .submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier])
      verify(submissionService, times(1))
        .processInitialChrisAck(
          eqTo(EmployerReference("999", "XYZ123")),
          eqTo(submissionId),
          any[String],
          any[String],
          any[Int],
          any[String],
          eqTo("http://chris.example/verification-gateway"),
          any[Instant],
          eqTo(ChrisPollJourney.Verification),
          any[VerificationSubmissionContext],
          any[SubmissionResult],
          any[Boolean]
        )(any[HeaderCarrier])
    }

    "returns 202 with ACCEPTED when service returns AcceptedStatus" in {
      val submissionService  = mock[SubmissionService]
      val xmlValidator       = mock[XmlValidator]
      val verificationSchema = mock[Schema]

      when(appConfig.cisVerificationSchema).thenReturn(verificationSchema)

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(xmlValidator.validate(any[NodeSeq], eqTo(verificationSchema)))
        .thenReturn(Success(()))

      mockProcessInitialChrisAckSuccess(submissionService)

      when(submissionService.submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[CisVerificationSubmission])
          val result  = mkSubmissionResult(ACCEPTED)

          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-verification-to-chris")
          .withBody(validVerificationJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitVerificationToChris(submissionId)(request)

      status(result) mustBe 202

      val js = contentAsJson(result)

      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "ACCEPTED"
      (js \ "responseEndPoint" \ "pollIntervalSeconds").as[Int] mustBe 15

      verify(submissionService, times(1))
        .submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier])
    }

    "returns 400 when request JSON is invalid" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      val badJson = Json.obj(
        "instanceId" -> "id-1"
      )

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-verification-to-chris")
          .withBody(badJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitVerificationToChris(submissionId)(request)

      status(result) mustBe BAD_REQUEST
      (contentAsJson(result) \ "message").isDefined mustBe true

      verifyNoInteractions(submissionService)
      verifyNoInteractions(xmlValidator)
    }

    "continues to submit to ChRIS when verification XML validation fails" in {
      val submissionService  = mock[SubmissionService]
      val xmlValidator       = mock[XmlValidator]
      val verificationSchema = mock[Schema]

      when(appConfig.cisVerificationSchema).thenReturn(verificationSchema)

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(xmlValidator.validate(any[NodeSeq], any[Schema]))
        .thenReturn(Failure(new Exception("invalid verification xml")))

      mockProcessInitialChrisAckSuccess(submissionService)

      when(submissionService.submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[CisVerificationSubmission])
          val result  = mkSubmissionResult(SUBMITTED)

          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-verification-to-chris")
          .withBody(validVerificationJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitVerificationToChris(submissionId)(request)

      status(result) mustBe OK

      val js = contentAsJson(result)

      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "SUBMITTED"

      verify(xmlValidator).validate(any[NodeSeq], any[Schema])

      verify(submissionService, times(1))
        .submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier])

      verify(submissionService, times(1))
        .processInitialChrisAck(
          eqTo(EmployerReference("999", "XYZ123")),
          eqTo(submissionId),
          any[String],
          any[String],
          any[Int],
          any[String],
          eqTo("http://chris.example/verification-gateway"),
          any[Instant],
          eqTo(ChrisPollJourney.Verification),
          any[VerificationSubmissionContext],
          any[SubmissionResult],
          any[Boolean]
        )(any[HeaderCarrier])
    }

    "returns 200 with FATAL_ERROR when initial ChRIS verification submit fails" in {
      val submissionService  = mock[SubmissionService]
      val xmlValidator       = mock[XmlValidator]
      val verificationSchema = mock[Schema]

      when(appConfig.cisVerificationSchema).thenReturn(verificationSchema)

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(xmlValidator.validate(any[NodeSeq], eqTo(verificationSchema)))
        .thenReturn(Success(()))

      when(submissionService.submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier]))
        .thenReturn(Future.failed(new RuntimeException("boom")))

      when(
        submissionService.processInitialChrisFailure(
          any[EmployerReference],
          any[String],
          any[String],
          any[String],
          eqTo(ChrisPollJourney.Verification),
          any[Option[StoredVerificationContext]],
          any[Option[GovTalkError]],
          eqTo(FATAL_ERROR),
          eqTo(false)
        )(any[HeaderCarrier])
      ).thenReturn(Future.successful(()))

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-verification-to-chris")
          .withBody(validVerificationJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitVerificationToChris(submissionId)(request)

      status(result) mustBe OK

      val js = contentAsJson(result)

      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "FATAL_ERROR"
      (js \ "error" \ "text").as[String] mustBe "Chris verification failure"

      verify(submissionService, times(1))
        .submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier])
      verify(submissionService, times(1))
        .processInitialChrisFailure(
          eqTo(EmployerReference("999", "XYZ123")),
          eqTo(submissionId),
          any[String],
          eqTo("http://chris.example/verification-gateway"),
          eqTo(ChrisPollJourney.Verification),
          any[Option[StoredVerificationContext]],
          any[Option[GovTalkError]],
          eqTo(FATAL_ERROR),
          eqTo(false)
        )(any[HeaderCarrier])
    }

    "passes isResubmission true when ChRIS verification submission fails" in {
      val submissionService  = mock[SubmissionService]
      val xmlValidator       = mock[XmlValidator]
      val verificationSchema = mock[Schema]

      when(appConfig.cisVerificationSchema).thenReturn(verificationSchema)

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(xmlValidator.validate(any[NodeSeq], eqTo(verificationSchema)))
        .thenReturn(Success(()))

      when(submissionService.submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier]))
        .thenReturn(Future.failed(new RuntimeException("boom")))

      when(
        submissionService.processInitialChrisFailure(
          any[EmployerReference],
          any[String],
          any[String],
          any[String],
          eqTo(ChrisPollJourney.Verification),
          any[Option[StoredVerificationContext]],
          any[Option[GovTalkError]],
          eqTo(FATAL_ERROR),
          eqTo(true)
        )(any[HeaderCarrier])
      ).thenReturn(Future.successful(()))

      val resubmissionJson = validVerificationJson.as[JsObject] ++ Json.obj(
        "isResubmission" -> true
      )

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-verification-to-chris")
          .withBody(resubmissionJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitVerificationToChris(submissionId)(request)

      status(result) mustBe OK

      val js = contentAsJson(result)

      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "FATAL_ERROR"
      (js \ "error" \ "text").as[String] mustBe "Chris verification failure"

      verify(submissionService, times(1))
        .submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier])
      verify(submissionService, times(1))
        .processInitialChrisFailure(
          eqTo(EmployerReference("999", "XYZ123")),
          eqTo(submissionId),
          any[String],
          eqTo(verificationGatewayUrl),
          eqTo(ChrisPollJourney.Verification),
          any[Option[StoredVerificationContext]],
          any[Option[GovTalkError]],
          eqTo(FATAL_ERROR),
          eqTo(true)
        )(any[HeaderCarrier])
    }

    "returns 502 BadGateway when handling initial ChRIS verification response fails" in {
      val submissionService  = mock[SubmissionService]
      val xmlValidator       = mock[XmlValidator]
      val verificationSchema = mock[Schema]

      when(appConfig.cisVerificationSchema).thenReturn(verificationSchema)

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(xmlValidator.validate(any[NodeSeq], eqTo(verificationSchema)))
        .thenReturn(Success(()))

      when(submissionService.submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[CisVerificationSubmission])
          val result  = mkSubmissionResult(ACCEPTED)

          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      mockProcessInitialChrisAckFailure(
        submissionService,
        new RuntimeException("verification ack persistence failed")
      )

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-verification-to-chris")
          .withBody(validVerificationJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitVerificationToChris(submissionId)(request)

      status(result) mustBe BAD_GATEWAY

      val js = contentAsJson(result)

      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "FATAL_ERROR"
      (js \ "error" \ "text").as[String] must include("verification ack persistence failed")

      verify(submissionService, times(1))
        .submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier])
    }

    "returns 400 when verification context cannot be built" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      val badVerificationJson = validVerificationJson.as[JsObject] ++ Json.obj(
        "verificationBatchResourceRef" -> "not-a-long"
      )

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-verification-to-chris")
          .withBody(badVerificationJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitVerificationToChris(submissionId)(request)

      status(result) mustBe BAD_REQUEST
      (contentAsJson(result) \ "message").as[String] must include("Invalid long value for verificationBatchResourceRef")

      verifyNoInteractions(submissionService)
      verifyNoInteractions(xmlValidator)
    }

    "uses verification ChRIS gateway URL when processing initial ack" in {
      val submissionService  = mock[SubmissionService]
      val xmlValidator       = mock[XmlValidator]
      val verificationSchema = mock[Schema]

      when(appConfig.cisVerificationSchema).thenReturn(verificationSchema)

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(xmlValidator.validate(any[NodeSeq], eqTo(verificationSchema)))
        .thenReturn(Success(()))

      when(
        submissionService.processInitialChrisAck(
          any[EmployerReference],
          any[String],
          any[String],
          any[String],
          any[Int],
          any[String],
          any[String],
          any[Instant],
          any[ChrisPollJourney],
          any[ChrisSubmissionContext],
          any[SubmissionResult],
          any[Boolean]
        )(any[HeaderCarrier])
      ).thenReturn(Future.successful(()))

      when(submissionService.submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[CisVerificationSubmission])
          val result  = mkSubmissionResult(SUBMITTED)

          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-verification-to-chris")
          .withBody(validVerificationJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitVerificationToChris(submissionId)(request)

      status(result) mustBe OK

      verify(submissionService, times(1))
        .processInitialChrisAck(
          eqTo(EmployerReference("999", "XYZ123")),
          eqTo(submissionId),
          any[String],
          any[String],
          any[Int],
          any[String],
          eqTo(verificationGatewayUrl),
          any[Instant],
          eqTo(ChrisPollJourney.Verification),
          any[VerificationSubmissionContext],
          any[SubmissionResult],
          eqTo(false)
        )(any[HeaderCarrier])
    }

    "passes isResubmission true when ChRIS verification acknowledgement is received" in {
      val submissionService  = mock[SubmissionService]
      val xmlValidator       = mock[XmlValidator]
      val verificationSchema = mock[Schema]

      when(appConfig.cisVerificationSchema).thenReturn(verificationSchema)

      val controller = mkController(
        submissionService = submissionService,
        xmlValidator = xmlValidator
      )

      when(xmlValidator.validate(any[NodeSeq], eqTo(verificationSchema)))
        .thenReturn(Success(()))

      mockProcessInitialChrisAckSuccess(submissionService)

      when(submissionService.submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier]))
        .thenAnswer { invocation =>
          val payload = invocation.getArgument(0, classOf[CisVerificationSubmission])
          val result  = mkSubmissionResult(ACCEPTED)

          Future.successful(
            result.copy(meta = result.meta.copy(correlationId = payload.correlationId))
          )
        }

      val resubmissionJson = validVerificationJson.as[JsObject] ++ Json.obj(
        "isResubmission" -> true
      )

      val request =
        FakeRequest(POST, s"/cis/submissions/$submissionId/submit-verification-to-chris")
          .withBody(resubmissionJson)
          .withHeaders(CONTENT_TYPE -> JSON)

      val result = controller.submitVerificationToChris(submissionId)(request)

      status(result) mustBe 202

      val js = contentAsJson(result)

      (js \ "submissionId").as[String] mustBe submissionId
      (js \ "status").as[String] mustBe "ACCEPTED"

      verify(submissionService, times(1))
        .submitVerificationToChris(any[CisVerificationSubmission])(any[HeaderCarrier])
      verify(submissionService, times(1))
        .processInitialChrisAck(
          eqTo(EmployerReference("999", "XYZ123")),
          eqTo(submissionId),
          any[String],
          any[String],
          any[Int],
          any[String],
          eqTo(verificationGatewayUrl),
          any[Instant],
          eqTo(ChrisPollJourney.Verification),
          any[VerificationSubmissionContext],
          any[SubmissionResult],
          eqTo(true)
        )(any[HeaderCarrier])
    }
  }

  "pollVerificationSubmission" - {

    "returns 200 with ACCEPTED status and override pollUrl when service returns ACCEPTED with pollUrl" in {
      val submissionService = mock[SubmissionService]
      val config            = mock[AppConfig]
      val xmlValidator      = mock[XmlValidator]

      when(config.chrisHost).thenReturn(Seq("chris.test"))
      when(config.useOverridePollResponseEndPoint).thenReturn(true)
      when(config.overridePollResponseEndPoint).thenReturn("override.chris.test")

      val controller = mkController(
        submissionService = submissionService,
        appConfig = config,
        xmlValidator = xmlValidator
      )

      val pollUrl         = "http://chris.test/poll"
      val overridePollUrl = "https://override.chris.test/poll"

      when(
        submissionService.pollSubmissionAndUpdateGovTalkStatus(
          eqTo(submissionId),
          eqTo(overridePollUrl),
          eqTo(ChrisPollJourney.Verification)
        )(any[HeaderCarrier])
      ).thenReturn(
        Future.successful(
          ChrisPollResponse(
            status = ACCEPTED,
            correlationId = "corr-123",
            pollUrl = Some(overridePollUrl),
            pollInterval = Some(10),
            error = None,
            irMarkReceived = None,
            lastMessageDate = None,
            acceptedTime = None
          )
        )
      )

      val req =
        FakeRequest(GET, s"/cis/submissions/verification/poll?submissionId=$submissionId&pollUrl=$pollUrl")

      val result = controller.pollVerificationSubmission(RedirectUrl(pollUrl), submissionId)(req)

      status(result) mustBe OK

      val js = contentAsJson(result)

      (js \ "status").as[String] mustBe "ACCEPTED"
      (js \ "correlationId").as[String] mustBe "corr-123"
      (js \ "pollUrl").as[String] mustBe overridePollUrl
      (js \ "intervalSeconds").as[Int] mustBe 10

      verify(submissionService)
        .pollSubmissionAndUpdateGovTalkStatus(
          eqTo(submissionId),
          eqTo(overridePollUrl),
          eqTo(ChrisPollJourney.Verification)
        )(any[HeaderCarrier])
    }

    "returns 200 with SUBMITTED status when service returns SUBMITTED" in {
      val submissionService = mock[SubmissionService]
      val config            = mock[AppConfig]
      val xmlValidator      = mock[XmlValidator]

      when(config.chrisHost).thenReturn(Seq("chris.test"))
      when(config.useOverridePollResponseEndPoint).thenReturn(false)

      val controller = mkController(
        submissionService = submissionService,
        appConfig = config,
        xmlValidator = xmlValidator
      )

      val pollUrl = "http://chris.test/poll"

      when(
        submissionService.pollSubmissionAndUpdateGovTalkStatus(
          eqTo(submissionId),
          eqTo(pollUrl),
          eqTo(ChrisPollJourney.Verification)
        )(any[HeaderCarrier])
      ).thenReturn(
        Future.successful(
          ChrisPollResponse(
            status = SUBMITTED,
            correlationId = "corr-123",
            pollUrl = None,
            pollInterval = None,
            error = None,
            irMarkReceived = Some("ir-mark-receipt"),
            lastMessageDate = Some("2026-04-02T10:15:30Z"),
            acceptedTime = Some("2026-04-02T10:16:30Z")
          )
        )
      )

      val req =
        FakeRequest(GET, s"/cis/submissions/verification/poll?submissionId=$submissionId&pollUrl=$pollUrl")

      val result = controller.pollVerificationSubmission(RedirectUrl(pollUrl), submissionId)(req)

      status(result) mustBe OK

      val js = contentAsJson(result)

      (js \ "status").as[String] mustBe "SUBMITTED"
      (js \ "correlationId").as[String] mustBe "corr-123"
      (js \ "pollUrl").asOpt[String] mustBe None
      (js \ "intervalSeconds").asOpt[Int] mustBe None
      (js \ "irMarkReceived").as[String] mustBe "ir-mark-receipt"
      (js \ "lastMessageDate").as[String] mustBe "2026-04-02T10:15:30Z"
      (js \ "acceptedTime").as[String] mustBe "2026-04-02T10:16:30Z"
    }

    "audit event" - {

      def mkVerificationPollController(pollStatus: SubmissionStatus) = {
        val submissionService = mock[SubmissionService]
        val config            = mock[AppConfig]
        val xmlValidator      = mock[XmlValidator]

        when(config.chrisHost).thenReturn(Seq("chris.test"))
        when(config.useOverridePollResponseEndPoint).thenReturn(false)

        val controller = mkController(
          submissionService = submissionService,
          appConfig = config,
          xmlValidator = xmlValidator
        )

        val pollUrl = "http://chris.test/poll"

        when(
          submissionService.pollSubmissionAndUpdateGovTalkStatus(
            eqTo(submissionId),
            eqTo(pollUrl),
            eqTo(ChrisPollJourney.Verification)
          )(any[HeaderCarrier])
        ).thenReturn(
          Future.successful(
            ChrisPollResponse(
              status = pollStatus,
              correlationId = "corr-123",
              pollUrl = None,
              pollInterval = None,
              error = None,
              irMarkReceived = None,
              lastMessageDate = None,
              acceptedTime = None
            )
          )
        )

        (controller, pollUrl)
      }

      Seq(SUBMITTED, SUBMITTED_NO_RECEIPT, DEPARTMENTAL_ERROR, FATAL_ERROR).foreach { terminalStatus =>
        s"sends VerificationPollResponse audit event for terminal status $terminalStatus" in {
          val (controller, pollUrl) = mkVerificationPollController(terminalStatus)

          val req    =
            FakeRequest(GET, s"/cis/submissions/verification/poll?submissionId=$submissionId&pollUrl=$pollUrl")
          val result = controller.pollVerificationSubmission(RedirectUrl(pollUrl), submissionId)(req)

          status(result) mustBe OK
          verify(mockAuditService).verificationPollResponseEvent(any())(any())
        }
      }

      "does not send VerificationPollResponse audit event for non-terminal status ACCEPTED" in {
        val (controller, pollUrl) = mkVerificationPollController(ACCEPTED)

        val req    =
          FakeRequest(GET, s"/cis/submissions/verification/poll?submissionId=$submissionId&pollUrl=$pollUrl")
        val result = controller.pollVerificationSubmission(RedirectUrl(pollUrl), submissionId)(req)

        status(result) mustBe OK
        verify(mockAuditService, never()).verificationPollResponseEvent(any())(any())
      }

      "does not send VerificationPollResponse audit event for non-terminal status STARTED" in {
        val (controller, pollUrl) = mkVerificationPollController(STARTED)

        val req    =
          FakeRequest(GET, s"/cis/submissions/verification/poll?submissionId=$submissionId&pollUrl=$pollUrl")
        val result = controller.pollVerificationSubmission(RedirectUrl(pollUrl), submissionId)(req)

        status(result) mustBe OK
        verify(mockAuditService, never()).verificationPollResponseEvent(any())(any())
      }
    }

    "returns 400 when pollUrl host is not allowed" in {
      val submissionService = mock[SubmissionService]
      val config            = mock[AppConfig]
      val xmlValidator      = mock[XmlValidator]

      when(config.chrisHost).thenReturn(Seq("chris.test"))

      val controller = mkController(
        submissionService = submissionService,
        appConfig = config,
        xmlValidator = xmlValidator
      )

      val req =
        FakeRequest(GET, s"/cis/submissions/verification/poll?submissionId=$submissionId&pollUrl=http://bad.host/poll")

      val result = controller.pollVerificationSubmission(RedirectUrl("http://bad.host/poll"), submissionId)(req)

      status(result) mustBe BAD_REQUEST
      (contentAsJson(result) \ "error").as[String] mustBe "pollUrl does not have the right host"

      verifyNoInteractions(submissionService)
    }

    "returns 401 when unauthorised" in {
      val submissionService = mock[SubmissionService]
      val xmlValidator      = mock[XmlValidator]

      val controller = mkController(
        submissionService = submissionService,
        auth = rejectingAuthAction,
        xmlValidator = xmlValidator
      )

      val pollUrl = "http://chris.test/poll"

      val req =
        FakeRequest(GET, s"/cis/submissions/verification/poll?submissionId=$submissionId&pollUrl=$pollUrl")

      val result = controller.pollVerificationSubmission(RedirectUrl(pollUrl), submissionId)(req)

      status(result) mustBe UNAUTHORIZED
      verifyNoInteractions(submissionService)
    }
  }

  private def mkMeta(
    corrId: String = "CID123",
    pollSecs: Int = 15,
    ts: Option[String] = None,
    err: Option[GovTalkError] = None
  ): GovTalkMeta =
    GovTalkMeta(
      qualifier = "response",
      function = "submit",
      className = "CIS300MR",
      correlationId = corrId,
      gatewayTimestamp = ts,
      responseEndPoint = ResponseEndPoint("/poll", pollSecs),
      error = err
    )

  private def mkSubmissionResult(
    status: SubmissionStatus,
    err: Option[GovTalkError] = None
  ): SubmissionResult =
    SubmissionResult(
      status = status,
      rawXml = "<ack/>",
      meta = mkMeta(err = err)
    )

}
