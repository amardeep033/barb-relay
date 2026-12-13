import { useState } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogHeader } from "@/components/ui/dialog";
import { ErrorMessage } from "@/components/shared/feedback";
import { useWorkspace } from "@/app/layouts/workspace-layout";
import { activityApi } from "./api";

export function CancelDeliveryButton({ deliveryIds, label = "Cancel delivery", disabled = false, onQueued }:
  { deliveryIds: string[]; label?: string; disabled?: boolean; onQueued?: () => void }) {
  const { app } = useWorkspace();
  const queries = useQueryClient();
  const [open, setOpen] = useState(false);
  const mutation = useMutation({
    mutationFn: () => activityApi.cancel(app!.id, deliveryIds),
    onSuccess: () => {
      void queries.invalidateQueries({ queryKey: ["activity", app!.id] });
      setOpen(false);
      onQueued?.();
    },
  });
  return <>
    <Button variant="outline" size="sm" disabled={disabled || deliveryIds.length === 0 || mutation.isPending}
      onClick={() => { mutation.reset(); setOpen(true); }}>{label}</Button>
    <Dialog open={open} onOpenChange={value => { if (!mutation.isPending) setOpen(value); }}>
      <DialogContent>
        <DialogHeader title={`Cancel ${deliveryIds.length === 1 ? "this delivery" : `${deliveryIds.length} deliveries`}?`}
          description="Cancellation is queued for processing. An HTTP request already in flight cannot be undone. Attempt history is preserved, and cancelled deliveries can be replayed." />
        <ErrorMessage error={mutation.error} />
        <div className="dialog-actions">
          <Button variant="outline" disabled={mutation.isPending} onClick={() => setOpen(false)}>Keep deliveries</Button>
          <Button disabled={mutation.isPending} onClick={() => mutation.mutate()}>{mutation.isPending ? "Requesting…" : "Confirm cancellation"}</Button>
        </div>
      </DialogContent>
    </Dialog>
  </>;
}
