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

package uk.gov.hmrc.constructionindustryscheme.services

import play.api.Logging
import uk.gov.hmrc.constructionindustryscheme.models.PollReportContent
import uk.gov.hmrc.http.HeaderCarrier

import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

@Singleton
class BatchPollerService @Inject() (
  submissionService: SubmissionService,
  generatePollReportService: GeneratePollReportService,
  monthlyReturnPollingProcessService: MonthlyReturnPollingProcessService,
  verificationPollingProcessService: VerificationPollingProcessService
)(implicit ec: ExecutionContext)
    extends Logging {

  def run(startTime: Long)(implicit hc: HeaderCarrier): Future[Unit] = {
    logger.info("[BatchPollerService][run] Calling F1 - Get Submissions To Poll")

    submissionService
      .getSubmissionsToPoll()
      .flatMap { submissions =>
        val verificationSubmissions  = submissions.verificationSubmissions
        val monthlyReturnSubmissions = submissions.monthlyReturnSubmissions

        logger.warn(
          s"[BatchPollerService][run] GetBatchPollSubmissions returned " +
            s"verificationSubmissions=${verificationSubmissions.size}, " +
            s"monthlyReturnSubmissions=${monthlyReturnSubmissions.size}"
        )

        if (
          verificationSubmissions.isEmpty &&
          monthlyReturnSubmissions.isEmpty
        ) {
          generatePollReportService
            .generatePollReport(
              Seq.empty[PollReportContent]
            )
            .map(_ => logSummary(0, 0, Seq.empty[PollReportContent]))
        } else {
          val verificationPollingProcess =
            Option
              .when(verificationSubmissions.nonEmpty) {
                runPollingProcess(
                  "Verification Polling Process",
                  Seq.empty[PollReportContent]
                ) {
                  verificationPollingProcessService.process(
                    verificationSubmissions
                  )
                }
              }
              .getOrElse(Future.successful(Seq.empty[PollReportContent]))

          val monthlyReturnPollingProcess =
            Option
              .when(monthlyReturnSubmissions.nonEmpty) {
                runPollingProcess(
                  "Monthly Return Polling Process",
                  Seq.empty[PollReportContent]
                ) {
                  monthlyReturnPollingProcessService.process(
                    monthlyReturnSubmissions,
                    startTime
                  )
                }
              }
              .getOrElse(Future.successful(Seq.empty[PollReportContent]))

          for {
            verificationReportContent  <- verificationPollingProcess
            monthlyReturnReportContent <- monthlyReturnPollingProcess
            allReportContent            = verificationReportContent ++ monthlyReturnReportContent
            _                          <- generatePollReportService.generatePollReport(allReportContent)
          } yield logSummary(verificationSubmissions.size, monthlyReturnSubmissions.size, allReportContent)
        }
      }
      .recover { case NonFatal(exception) =>
        logger.error(
          "[BatchPollerService][run] Failed to get submission to poll",
          exception
        )
        logger.error("[BatchPollerService][summary] outcome=failed")
      }
  }

  // Single, stable-format line per run so Kibana can search and alert on it.
  private def logSummary(
    verificationCount: Int,
    monthlyReturnCount: Int,
    reportContent: Seq[PollReportContent]
  ): Unit =
    logger.warn(
      s"[BatchPollerService][summary] outcome=completed " +
        s"verificationSubmissions=$verificationCount " +
        s"monthlyReturnSubmissions=$monthlyReturnCount " +
        s"reportRows=${reportContent.size} " +
        s"notPolled=${reportContent.count(_.correlationId == NotPolledCorrelationId)}"
    )

  private val NotPolledCorrelationId = "(not polled)"

  private def runPollingProcess[A](
    processName: String,
    fallback: => A
  )(
    process: => Future[A]
  ): Future[A] =
    process.recover { case NonFatal(exception) =>
      logger.error(
        s"[BatchPollerService][run] $processName failed",
        exception
      )

      fallback
    }
}
