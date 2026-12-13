import { useState } from "react";
import { Checkbox } from "@/components/ui/checkbox";
import { CancelDeliveryButton } from "./cancel-button";
import {statusColumn} from "@/components/shared/column-filter";
import { useTracking } from "./tracking-context";
import type { ColumnDef } from "@tanstack/react-table";
import { DataTable } from "@/components/shared/data-table";
import type { Page } from "@/types/api";
import type { Delivery } from "./types";
import { StatusBadge, Timestamp, deliveryLastResult } from "./shared";
import { ReplayButton } from "./replay-button";
export function DeliveriesTable({
  data,
  page,
  onPage,
  failed = false,
  status="",onStatus,
}: {
  data: Page<Delivery>;
  page: number;
  onPage: (page: number) => void;
  failed?: boolean;
  status?:string;onStatus?:(value:string)=>void;
}) {
  const {open}=useTracking();
  const [selected, setSelected] = useState<string[]>([]);
  const pending = data.items.filter(delivery => (delivery.status === "PENDING" || delivery.status === "RETRY_SCHEDULED") && !delivery.cancellationRequested).map(delivery => delivery.id);
  const selectedPending = selected.filter(id => pending.includes(id));
  const columns: ColumnDef<Delivery>[] = [
    {
      header: "Delivery",
      accessorKey: "id",
      cell: ({ row }) => (
        <div>
          <code>{row.original.id.slice(0, 8)}…</code>
          {row.original.replayOfId && (
            <span className="replay-label">Replay</span>
          )}
        </div>
      ),
    },
    {
      header: "Destination",
      accessorKey: "endpointUrl",
      cell: ({ row }) => (
        <div className="delivery-destination">
          <span title={row.original.endpointUrl}>
            {row.original.endpointUrl}
          </span>
          <code>{row.original.eventType}</code>
        </div>
      ),
    },
    {
      header: "Status",
      accessorKey: "status",
      cell: ({ row }) => <StatusBadge status={row.original.status} />,
    },
    { header: "Attempts", accessorKey: "attemptCount",
      cell: ({ row }) => <span>{row.original.attemptCount}{row.original.maxAttempts != null && `/${row.original.maxAttempts}`}</span> },
    {
      header: "Last result",
      accessorKey: "httpStatus",
      cell: ({ row }) => <span>{deliveryLastResult(row.original)}</span>,
    },
    { header: "Next retry", accessorKey: "nextAttemptAt",
      cell: ({ row }) => row.original.nextAttemptAt ? <Timestamp value={row.original.nextAttemptAt} /> : <span>—</span> },
    {
      header: "Updated",
      accessorKey: "updatedAt",
      cell: ({ getValue }) => <Timestamp value={getValue<string>()} />,
    },
    {
      header: "Actions",
      id: "actions",
      cell: ({ row }) => (
        <div className="flex gap-2">
          {(row.original.status === "PENDING" || row.original.status === "RETRY_SCHEDULED") && <CancelDeliveryButton deliveryIds={[row.original.id]}
            disabled={row.original.cancellationRequested} label={row.original.cancellationRequested ? "Cancellation requested" : "Cancel"} />}
          {(row.original.status === "DEAD" || row.original.status === "CANCELLED") && (
            <ReplayButton delivery={row.original} />
          )}
        </div>
      ),
    },
  ];
  if (!failed) columns.splice(1, 0, {
    id: "selection",
    header: () => <Checkbox aria-label="Select pending deliveries on this page" disabled={pending.length === 0}
      checked={pending.length > 0 && selectedPending.length === pending.length}
      onCheckedChange={checked => setSelected(checked === true ? pending : [])} />,
    cell: ({ row }) => <Checkbox aria-label={`Select delivery ${row.original.id}`}
      disabled={!pending.includes(row.original.id)} checked={selectedPending.includes(row.original.id)}
      onCheckedChange={checked => setSelected(previous => checked === true ? [...new Set([...previous, row.original.id])] : previous.filter(id => id !== row.original.id))} />,
  });
  return (
    <>
    {!failed && <div className="activity-toolbar"><CancelDeliveryButton deliveryIds={selectedPending}
      label={`Cancel selected (${selectedPending.length})`} onQueued={() => setSelected([])} /></div>}
    <DataTable
      data={data}
      columns={columns}
      columnFilters={onStatus&&!failed?{status:statusColumn(status,onStatus,[{value:"PENDING",label:"Pending"},{value:"RETRY_SCHEDULED",label:"Retry scheduled"},{value:"SUCCEEDED",label:"Succeeded"},{value:"DEAD",label:"Failed"},{value:"CANCELLED",label:"Cancelled"}])}:undefined}
      onInspect={delivery=>open({kind:failed?"dead-letter":"delivery",id:delivery.id})}
      inspectLabel={failed?"View dead letter":"View delivery"}
      page={page}
      onPage={onPage}
      emptyTitle={failed ? "No failed deliveries" : "No matching deliveries"}
      emptyDescription={
        failed
          ? "Permanently failed deliveries appear here for inspection and replay."
          : "Send an event or adjust the current filters."
      }
    />
    </>
  );
}
