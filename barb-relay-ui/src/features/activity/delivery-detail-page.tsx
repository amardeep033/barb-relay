import { useParams } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { Clock3, Globe2 } from "lucide-react";
import { useWorkspace } from "@/app/layouts/workspace-layout";
import {
  CopyButton,
  ErrorMessage,
  Loading,
} from "@/components/shared/feedback";
import { activityApi } from "./api";
import { JsonPanel, LiveRefresh, StatusBadge, Timestamp, deliveryLastResult } from "./shared";
import { TrackingNav, TrackingNext } from "./tracking-nav";
import { TrackingRedirect } from "./tracking-redirect";
import { CancelDeliveryButton } from "./cancel-button";
import { ReplayButton } from "./replay-button";
export function DeliveryContent({deliveryId,deadLetter=false}:{deliveryId:string;deadLetter?:boolean}) {
  const { app } = useWorkspace();
  const query = useQuery({
    queryKey: ["activity", app!.id, "delivery", deliveryId],
    queryFn: ({ signal }) => activityApi.delivery(app!.id, deliveryId, signal),
    staleTime: 1000,
    refetchInterval: 3000,
  });
  if (query.isPending) return <Loading />;
  if (query.isError)
    return (
      <ErrorMessage error={query.error} retry={() => void query.refetch()} />
    );
  const { delivery, attempts, requestBody } = query.data;
  return (
    <>
      <TrackingNav previous={{kind:"event",id:delivery.eventId}}>
        {!deadLetter&&delivery.status==="DEAD"&&<TrackingNext view={{kind:"dead-letter",id:delivery.id}}>View in dead letters</TrackingNext>}
        {delivery.replayId&&<TrackingNext view={{kind:"delivery",id:delivery.replayId}}>View replay</TrackingNext>}
        {delivery.replayOfId&&<TrackingNext view={{kind:"delivery",id:delivery.replayOfId}}>View original in deliveries</TrackingNext>}
      </TrackingNav>
      {deadLetter&&delivery.status==="DEAD"&&<p className="dead-letter-notice">Final failed delivery. Replay creates a new delivery and preserves this history.</p>}
      <div className="delivery-heading">
        <div className="id-detail">
          <code>{delivery.id}</code>
          <CopyButton value={delivery.id} />
          <StatusBadge status={delivery.status} />
        </div>
        <div className="flex gap-2 items-center">
          {(delivery.status === "PENDING" || delivery.status === "RETRY_SCHEDULED") && <CancelDeliveryButton deliveryIds={[delivery.id]}
            disabled={delivery.cancellationRequested} label={delivery.cancellationRequested ? "Cancellation requested" : "Cancel delivery"} />}
          <LiveRefresh
            refreshing={query.isFetching}
            refresh={() => void query.refetch()}
          />
          {(delivery.status === "DEAD" || delivery.status === "CANCELLED") && !delivery.replayId && <ReplayButton delivery={delivery} />}
        </div>
      </div>
      {(delivery.status === "DEAD" || delivery.status === "CANCELLED") &&
        !delivery.canReplay &&
        !delivery.replayId && (
          <p className="field-hint">{delivery.replayReason}</p>
        )}
      <section className="panel delivery-metadata">
        <div className="destination-heading">
          <Globe2 size={18} />
          <strong>{delivery.endpointUrl}</strong>
        </div>
        <dl>
          <div>
            <dt>Event</dt>
            <dd>
              <code>{delivery.eventType}</code>
            </dd>
          </div>
          <div>
            <dt>Attempts</dt>
            <dd>{delivery.attemptCount}{delivery.maxAttempts != null && `/${delivery.maxAttempts}`}</dd>
          </div>
          <div>
            <dt>Last result</dt>
            <dd>{deliveryLastResult(delivery)}</dd>
          </div>
          <div>
            <dt>Created</dt>
            <dd>
              <Timestamp value={delivery.createdAt} />
            </dd>
          </div>
          {delivery.nextAttemptAt && <div><dt>Next scheduled retry</dt><dd><Timestamp value={delivery.nextAttemptAt} /></dd></div>}
        </dl>
        {delivery.error && <p className="delivery-error">{delivery.error}</p>}
      </section>
      <JsonPanel title="Webhook request body" value={requestBody} />
      <section className="panel attempts-panel">
        <div className="panel-heading">
          <h2>
            Delivery attempts{" "}
            <span className="count-badge">{attempts.length}</span>
          </h2>
          <span className="muted">Oldest first</span>
        </div>
        {attempts.length === 0 && (
          <p className="muted">
            {delivery.status === "DEAD" || delivery.status === "CANCELLED"
              ? "No HTTP attempt results were recorded before this terminal decision."
              : delivery.attemptCount === 0
              ? "Waiting for the delivery worker. Attempts will appear here automatically."
              : "Detailed attempts are unavailable for deliveries processed before this upgrade."}
          </p>
        )}
        {attempts.length > 0 && attempts.length < delivery.attemptCount && (
          <p className="field-hint">
            Some attempt details are still arriving or were processed before
            this upgrade.
          </p>
        )}
        {attempts.map((attempt, index) => (
          <details
            className="attempt-item"
            key={attempt.attemptNumber}
            open={index === attempts.length - 1}
          >
            <summary>
              <span className="attempt-number">{attempt.attemptNumber}</span>
              <strong>Attempt {attempt.attemptNumber}</strong>
              <span
                className={`badge ${attempt.error ? "status-danger" : "status-success"}`}
              >
                {attempt.httpStatus
                  ? `HTTP ${attempt.httpStatus}`
                  : "Network error"}
              </span>
              <span className="attempt-time">
                <Clock3 size={12} />
                {attempt.durationMs} ms
              </span>
              <span className="muted">
                <Timestamp value={attempt.startedAt} />
              </span>
            </summary>
            <div className="attempt-content">
              {attempt.error && (
                <p className="delivery-error">{attempt.error}</p>
              )}
              <div className="response-heading">
                <h3>Response preview</h3>
                {attempt.contentType && <code>{attempt.contentType}</code>}
                {attempt.responseTruncated && (
                  <span className="badge status-warning">
                    Truncated · first 4 KB
                  </span>
                )}
              </div>
              <pre className="code-block">
                {attempt.responseBody === null
                  ? "No text response captured."
                  : attempt.responseBody === ""
                    ? "Empty response body."
                    : attempt.responseBody}
              </pre>
              <p className="field-hint">
                Completed <Timestamp value={attempt.completedAt} />
              </p>
            </div>
          </details>
        ))}
      </section>
    </>
  );
}
export default function DeliveryDetailPage() {
 const {deliveryId=""}=useParams();return <TrackingRedirect kind="delivery" id={deliveryId} section="deliveries"/>;
}
