CREATE SCHEMA IF NOT EXISTS barb_relay_delivery;

CREATE TABLE IF NOT EXISTS barb_relay_delivery.deliveries (
    id uuid NOT NULL,
    event_id uuid NOT NULL,
    application_id uuid NOT NULL,
    endpoint_id uuid NOT NULL,
    command jsonb NOT NULL,
    status character varying(32) DEFAULT 'PENDING'::character varying NOT NULL,
    is_final boolean DEFAULT false NOT NULL,
    finalized_at timestamp with time zone,
    completion_message_id uuid,
    status_message_id uuid,
    attempt_count integer DEFAULT 0 NOT NULL,
    status_sequence bigint DEFAULT 0 NOT NULL,
    http_status integer,
    last_error character varying(1000),
    next_attempt_at timestamp with time zone,
    expires_at timestamp with time zone,
    cancel_requested boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    replay_of_id uuid,
    processing_claim_token uuid,
    processing_claim_until timestamp with time zone,
    CONSTRAINT deliveries_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'SUCCEEDED'::character varying, 'RETRY_SCHEDULED'::character varying, 'DEAD'::character varying, 'CANCELLED'::character varying])::text[]))),
    CONSTRAINT deliveries_final_check CHECK (is_final = (status IN ('SUCCEEDED','DEAD','CANCELLED')) AND is_final = (finalized_at IS NOT NULL) AND is_final = (completion_message_id IS NOT NULL)),
    CONSTRAINT deliveries_pkey PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS barb_relay_delivery.delivery_attempts (
    delivery_id uuid NOT NULL,
    attempt_number integer NOT NULL,
    http_status integer,
    error character varying(1000),
    started_at timestamp with time zone NOT NULL,
    completed_at timestamp with time zone NOT NULL,
    response_body text,
    content_type character varying(256),
    response_truncated boolean DEFAULT false NOT NULL,
    CONSTRAINT delivery_attempts_pkey PRIMARY KEY (delivery_id, attempt_number),
    CONSTRAINT delivery_attempts_delivery_id_fkey FOREIGN KEY (delivery_id) REFERENCES barb_relay_delivery.deliveries(id)
);

CREATE TABLE IF NOT EXISTS barb_relay_delivery.delivery_inbox (
    message_id uuid NOT NULL,
    delivery_id uuid NOT NULL,
    processed_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT delivery_inbox_pkey PRIMARY KEY (message_id),
    CONSTRAINT delivery_inbox_delivery_id_fkey FOREIGN KEY (delivery_id) REFERENCES barb_relay_delivery.deliveries(id)
);

CREATE TABLE IF NOT EXISTS barb_relay_delivery.outbox_messages (
    id uuid NOT NULL,
    aggregate_id uuid NOT NULL,
    exchange_name character varying(120) NOT NULL,
    routing_key character varying(120) NOT NULL,
    payload jsonb NOT NULL,
    traceparent text,
    tracestate text,
    attempt_count integer DEFAULT 0 NOT NULL,
    available_at timestamp with time zone DEFAULT now() NOT NULL,
    locked_until timestamp with time zone,
    claim_token uuid,
    published_at timestamp with time zone,
    last_error character varying(200),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT outbox_messages_pkey PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS idx_deliveries_event ON barb_relay_delivery.deliveries USING btree (event_id);

CREATE UNIQUE INDEX IF NOT EXISTS idx_delivery_replay_source ON barb_relay_delivery.deliveries USING btree (replay_of_id) WHERE (replay_of_id IS NOT NULL);

CREATE UNIQUE INDEX IF NOT EXISTS idx_initial_delivery_target ON barb_relay_delivery.deliveries USING btree (event_id, endpoint_id) WHERE (replay_of_id IS NULL);

CREATE INDEX IF NOT EXISTS idx_outbox_pending ON barb_relay_delivery.outbox_messages USING btree (available_at, created_at) WHERE (published_at IS NULL);

CREATE UNIQUE INDEX IF NOT EXISTS idx_completion_message ON barb_relay_delivery.deliveries(completion_message_id) WHERE is_final;
CREATE INDEX IF NOT EXISTS idx_final_delivery_cursor ON barb_relay_delivery.deliveries(finalized_at,id) WHERE is_final;

-- Upgrade previously initialized databases; trace metadata is optional for old rows.
ALTER TABLE barb_relay_delivery.outbox_messages ADD COLUMN IF NOT EXISTS traceparent text;
ALTER TABLE barb_relay_delivery.outbox_messages ADD COLUMN IF NOT EXISTS tracestate text;

-- Upgrade existing deliveries without changing their business status or attempt history.
ALTER TABLE barb_relay_delivery.deliveries ADD COLUMN IF NOT EXISTS processing_claim_token uuid;
ALTER TABLE barb_relay_delivery.deliveries ADD COLUMN IF NOT EXISTS processing_claim_until timestamp with time zone;

-- Existing accepted work keeps its original creation-based lifetime.
ALTER TABLE barb_relay_delivery.deliveries ADD COLUMN IF NOT EXISTS expires_at timestamptz;
ALTER TABLE barb_relay_delivery.deliveries ADD COLUMN IF NOT EXISTS cancel_requested boolean NOT NULL DEFAULT false;
UPDATE barb_relay_delivery.deliveries
SET expires_at=coalesce((command->>'expiresAt')::timestamptz, (command->>'createdAt')::timestamptz + interval '24 hours')
WHERE expires_at IS NULL;
CREATE INDEX IF NOT EXISTS deliveries_expiration_idx ON barb_relay_delivery.deliveries(expires_at,id) WHERE NOT is_final;

ALTER TABLE barb_relay_delivery.deliveries DROP CONSTRAINT IF EXISTS deliveries_status_check, ADD CONSTRAINT deliveries_status_check CHECK (status IN ('PENDING','SUCCEEDED','DEAD','CANCELLED','RETRY_SCHEDULED'));
ALTER TABLE barb_relay_delivery.deliveries DROP CONSTRAINT IF EXISTS deliveries_final_check, ADD CONSTRAINT deliveries_final_check CHECK (
    is_final = (status IN ('SUCCEEDED','DEAD','CANCELLED')) AND is_final = (finalized_at IS NOT NULL)
    AND is_final = (completion_message_id IS NOT NULL));

-- Latest status identity is stable across broker publication and reconciliation reads.
ALTER TABLE barb_relay_delivery.deliveries ADD COLUMN IF NOT EXISTS status_message_id uuid;
UPDATE barb_relay_delivery.deliveries
SET status_message_id=coalesce(completion_message_id,gen_random_uuid())
WHERE status_sequence>0 AND status_message_id IS NULL;
CREATE INDEX IF NOT EXISTS idx_delivery_status_cursor ON barb_relay_delivery.deliveries(updated_at,id) WHERE status_sequence>0;
