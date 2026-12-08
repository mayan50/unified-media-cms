-- Unified Media CMS clean-schema baseline.
--
-- This project intentionally does not upgrade pre-DB-01 development databases. A schema that
-- predates Flyway must be recreated explicitly; baseline-on-migrate remains disabled so an old,
-- partially compatible schema can never be marked current by accident.

CREATE TABLE public.app_settings (
    created_at timestamp(6) without time zone,
    updated_at timestamp(6) without time zone,
    id uuid NOT NULL,
    setting_key character varying(100) NOT NULL,
    setting_value jsonb NOT NULL
);


--
-- Name: asset_attachments; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.asset_attachments (
    is_primary boolean NOT NULL,
    created_at timestamp(6) without time zone,
    file_size bigint,
    asset_id uuid NOT NULL,
    id uuid NOT NULL,
    language character varying(16),
    storage_node_id uuid NOT NULL,
    attachment_role character varying(50) NOT NULL,
    mime_type character varying(128),
    source_url character varying(512),
    relative_path character varying(1024) NOT NULL,
    file_name character varying(255) NOT NULL
);


--
-- Name: asset_categories; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.asset_categories (
    asset_id uuid NOT NULL,
    category_id uuid NOT NULL
);


--
-- Name: asset_characters; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.asset_characters (
    sort_order integer,
    created_at timestamp(6) without time zone,
    asset_id uuid NOT NULL,
    id uuid NOT NULL,
    real_creator_id uuid,
    character_type character varying(50) NOT NULL,
    source character varying(50),
    avatar_url character varying(512),
    character_name character varying(255) NOT NULL,
    description text,
    CONSTRAINT asset_characters_character_type_check CHECK (((character_type)::text = ANY ((ARRAY['PROTAGONIST'::character varying, 'ANTAGONIST'::character varying, 'SUPPORTING'::character varying, 'LEAD'::character varying, 'MAIN'::character varying, 'GUEST'::character varying])::text[])))
);


--
-- Name: asset_creators; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.asset_creators (
    created_at timestamp(6) without time zone,
    asset_id uuid NOT NULL,
    creator_id uuid NOT NULL,
    id uuid NOT NULL,
    role character varying(32) NOT NULL,
    CONSTRAINT asset_creators_role_check CHECK (((role)::text = ANY ((ARRAY['AUTHOR'::character varying, 'TRANSLATOR'::character varying, 'ILLUSTRATOR'::character varying, 'EDITOR'::character varying])::text[])))
);


--
-- Name: asset_files; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.asset_files (
    created_at timestamp(6) without time zone,
    file_size bigint,
    updated_at timestamp(6) without time zone,
    asset_id uuid NOT NULL,
    id uuid NOT NULL,
    storage_node_id uuid NOT NULL,
    content_hash character varying(32),
    media_category character varying(50) NOT NULL,
    media_format character varying(50) NOT NULL,
    mime_type character varying(100) NOT NULL,
    remote_path character varying(1024) NOT NULL,
    file_name character varying(255) NOT NULL,
    media_details jsonb NOT NULL
);


--
-- Name: asset_tags; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.asset_tags (
    asset_id uuid NOT NULL,
    tag_id uuid NOT NULL
);


--
-- Name: assets; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.assets (
    publish_year integer,
    created_at timestamp(6) without time zone,
    updated_at timestamp(6) without time zone,
    id uuid NOT NULL,
    media_type character varying(50) NOT NULL,
    title character varying(500) NOT NULL,
    cover_url character varying(2000),
    original_title character varying(255),
    summary text,
    tagline text,
    locked_fields jsonb
);


--
-- Name: book_details; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.book_details (
    chapter_count integer,
    pages integer,
    published_date date,
    rating numeric(3,1),
    series_number numeric(38,2),
    total_books integer,
    created_at timestamp(6) without time zone,
    updated_at timestamp(6) without time zone,
    word_count bigint,
    asset_id uuid,
    id uuid NOT NULL,
    completion_status character varying(20),
    language character varying(255),
    publisher character varying(255),
    series_name character varying(255),
    subtitle character varying(255),
    extra_data jsonb,
    locked_fields jsonb
);


--
-- Name: categories; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.categories (
    created_at timestamp(6) without time zone,
    id uuid NOT NULL,
    media_type character varying(50),
    name character varying(50) NOT NULL
);


--
-- Name: creators; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.creators (
    created_at timestamp(6) without time zone,
    id uuid NOT NULL,
    name character varying(100) NOT NULL
);


--
-- Name: external_ids; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.external_ids (
    created_at timestamp(6) without time zone,
    asset_id uuid,
    id uuid NOT NULL,
    source character varying(50) NOT NULL,
    identifier character varying(100) NOT NULL,
    url character varying(255),
    metadata jsonb
);


--
-- Name: languages; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.languages (
    sort_order integer,
    created_at timestamp(6) without time zone,
    id uuid NOT NULL,
    code character varying(20) NOT NULL,
    short_name character varying(20),
    name character varying(50) NOT NULL,
    native_name character varying(50)
);


--
-- Name: managed_secrets; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.managed_secrets (
    key_version integer NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    row_version bigint NOT NULL,
    updated_at timestamp(6) without time zone,
    id uuid NOT NULL,
    algorithm character varying(64) NOT NULL,
    ciphertext bytea NOT NULL,
    nonce bytea NOT NULL
);


--
-- Name: media_ratings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.media_ratings (
    max_value numeric(4,1) NOT NULL,
    rating_value numeric(4,2) NOT NULL,
    created_at timestamp(6) without time zone,
    rating_count bigint,
    updated_at timestamp(6) without time zone,
    asset_id uuid NOT NULL,
    id uuid NOT NULL,
    source_platform character varying(50) NOT NULL
);


--
-- Name: media_reviews; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.media_reviews (
    likes_count integer,
    rating numeric(3,1),
    created_at timestamp(6) without time zone,
    asset_id uuid NOT NULL,
    id uuid NOT NULL,
    user_id uuid,
    source_platform character varying(50) NOT NULL,
    author character varying(100) NOT NULL,
    avatar_url character varying(512),
    content text NOT NULL
);


--
-- Name: media_tracks; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.media_tracks (
    line_number integer,
    track_index integer NOT NULL,
    created_at timestamp(6) without time zone,
    duration_ms bigint,
    start_time_ms bigint,
    stream_size bigint,
    asset_id uuid NOT NULL,
    id uuid NOT NULL,
    title character varying(255) NOT NULL
);


--
-- Name: pipeline_asset_decisions; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.pipeline_asset_decisions (
    required_slot boolean NOT NULL,
    created_at timestamp(6) without time zone NOT NULL,
    resolved_at timestamp(6) without time zone,
    version bigint,
    id uuid NOT NULL,
    role_kind character varying(16) NOT NULL,
    run_id uuid NOT NULL,
    status character varying(16) NOT NULL,
    task_id uuid NOT NULL,
    slot_cardinality character varying(20) NOT NULL,
    resolution_type character varying(24),
    decision_id character varying(64) NOT NULL,
    role_name character varying(64) NOT NULL,
    slot_key character varying(64) NOT NULL,
    recommended_candidate_id character varying(128),
    safe_summaries_json text,
    selected_candidate_ids_json text
);


--
-- Name: pipeline_jobs; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.pipeline_jobs (
    interval_seconds integer,
    trigger_enabled boolean,
    created_at timestamp(6) without time zone,
    last_triggered_at timestamp(6) with time zone,
    next_triggered_at timestamp(6) with time zone,
    updated_at timestamp(6) without time zone,
    id uuid NOT NULL,
    input_storage_node_id uuid,
    template_id uuid,
    source_file_action character varying(20),
    trigger_mode character varying(20),
    status character varying(50) NOT NULL,
    cron_expression character varying(60),
    name character varying(200),
    error_message text,
    input_path character varying(255),
    execution_graph jsonb NOT NULL,
    job_configs jsonb,
    trigger_config jsonb
);


--
-- Name: pipeline_runs; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.pipeline_runs (
    cancel_requested_at timestamp(6) without time zone,
    created_at timestamp(6) without time zone,
    finished_at timestamp(6) without time zone,
    started_at timestamp(6) without time zone,
    updated_at timestamp(6) without time zone,
    id uuid NOT NULL,
    input_storage_node_id_snapshot uuid,
    job_id uuid NOT NULL,
    source_file_action_snapshot character varying(20),
    trigger_type character varying(20) NOT NULL,
    status character varying(30) NOT NULL,
    error_message character varying(255),
    input_path_snapshot character varying(255),
    status_message text,
    execution_graph_snapshot jsonb,
    job_configs_snapshot jsonb,
    CONSTRAINT pipeline_runs_status_check CHECK (((status)::text = ANY ((ARRAY['QUEUED'::character varying, 'RUNNING'::character varying, 'CANCELLING'::character varying, 'SUCCESS'::character varying, 'FAILED'::character varying, 'PENDING_ARBITRATION'::character varying, 'SKIPPED'::character varying, 'CANCELLED'::character varying])::text[]))),
    CONSTRAINT pipeline_runs_trigger_type_check CHECK (((trigger_type)::text = ANY ((ARRAY['MANUAL'::character varying, 'CRON'::character varying, 'INTERVAL'::character varying, 'WATCH'::character varying, 'RECOVERY'::character varying, 'LEGACY'::character varying])::text[])))
);


--
-- Name: pipeline_task_node_logs; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.pipeline_task_node_logs (
    node_attempt_no integer NOT NULL,
    sequence_no integer,
    task_attempt_no integer NOT NULL,
    created_at timestamp(6) without time zone,
    duration_ms bigint,
    end_time timestamp(6) without time zone,
    start_time timestamp(6) without time zone,
    updated_at timestamp(6) without time zone,
    id uuid NOT NULL,
    run_id uuid,
    task_id uuid NOT NULL,
    scrape_status character varying(20),
    status character varying(20) NOT NULL,
    trigger_type character varying(20) NOT NULL,
    node_id character varying(100),
    node_label character varying(100),
    node_name character varying(100) NOT NULL,
    error_message character varying(2000),
    log_output text
);


--
-- Name: pipeline_tasks; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.pipeline_tasks (
    ai_requested boolean,
    current_attempt_no integer DEFAULT 1 NOT NULL,
    manual_override boolean,
    created_at timestamp(6) without time zone,
    updated_at timestamp(6) without time zone,
    asset_id uuid,
    id uuid NOT NULL,
    job_id uuid NOT NULL,
    run_id uuid NOT NULL,
    scrape_status character varying(20),
    status character varying(50) NOT NULL,
    last_completed_node character varying(100),
    last_completed_node_id character varying(100),
    arbitration_data text,
    error_message character varying(255),
    file_path character varying(255),
    CONSTRAINT ck_pipeline_tasks_current_attempt_no_positive CHECK ((current_attempt_no >= 1))
);


--
-- Name: storage_nodes; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.storage_nodes (
    is_maintaining boolean,
    is_readonly boolean,
    auto_switch_threshold bigint,
    created_at timestamp(6) without time zone,
    id uuid NOT NULL,
    provider_type character varying(50) NOT NULL,
    name character varying(100) NOT NULL,
    base_path character varying(1024),
    connection_config jsonb NOT NULL
);


--
-- Name: storage_routings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.storage_routings (
    priority integer NOT NULL,
    created_at timestamp(6) without time zone,
    id uuid NOT NULL,
    primary_node_id uuid NOT NULL,
    attachment_role character varying(50) NOT NULL,
    media_category character varying(50) NOT NULL,
    path_template character varying(512) NOT NULL
);


--
-- Name: sys_ops_jobs; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.sys_ops_jobs (
    failed_count integer,
    success_count integer,
    total_count integer,
    created_at timestamp(6) without time zone,
    finished_at timestamp(6) without time zone,
    id uuid NOT NULL,
    status character varying(30) NOT NULL,
    job_type character varying(50) NOT NULL,
    payload jsonb
);


--
-- Name: sys_ops_tasks; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.sys_ops_tasks (
    retry_count integer,
    created_at timestamp(6) without time zone,
    finished_at timestamp(6) without time zone,
    id uuid NOT NULL,
    job_id uuid NOT NULL,
    status character varying(30) NOT NULL,
    task_key character varying(100) NOT NULL,
    error_message text,
    payload jsonb
);


--
-- Name: tags; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.tags (
    created_at timestamp(6) without time zone,
    id uuid NOT NULL,
    name character varying(50) NOT NULL
);


--
-- Name: templates; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.templates (
    is_default boolean,
    created_at timestamp(6) without time zone,
    updated_at timestamp(6) without time zone,
    id uuid NOT NULL,
    name character varying(100) NOT NULL,
    description character varying(255),
    graph_payload jsonb NOT NULL
);


--
-- Name: trash_files; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.trash_files (
    created_at timestamp(6) without time zone,
    deleted_at timestamp(6) without time zone,
    file_size bigint,
    id uuid NOT NULL,
    storage_node_id uuid NOT NULL,
    status character varying(20) NOT NULL,
    source character varying(50) NOT NULL,
    file_path character varying(1024) NOT NULL
);


--
-- Name: app_settings app_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.app_settings
    ADD CONSTRAINT app_settings_pkey PRIMARY KEY (id);


--
-- Name: app_settings app_settings_setting_key_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.app_settings
    ADD CONSTRAINT app_settings_setting_key_key UNIQUE (setting_key);


--
-- Name: asset_attachments asset_attachments_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_attachments
    ADD CONSTRAINT asset_attachments_pkey PRIMARY KEY (id);


--
-- Name: asset_categories asset_categories_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_categories
    ADD CONSTRAINT asset_categories_pkey PRIMARY KEY (asset_id, category_id);


--
-- Name: asset_characters asset_characters_asset_id_character_name_character_type_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_characters
    ADD CONSTRAINT asset_characters_asset_id_character_name_character_type_key UNIQUE (asset_id, character_name, character_type);


--
-- Name: asset_characters asset_characters_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_characters
    ADD CONSTRAINT asset_characters_pkey PRIMARY KEY (id);


--
-- Name: asset_creators asset_creators_asset_id_creator_id_role_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_creators
    ADD CONSTRAINT asset_creators_asset_id_creator_id_role_key UNIQUE (asset_id, creator_id, role);


--
-- Name: asset_creators asset_creators_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_creators
    ADD CONSTRAINT asset_creators_pkey PRIMARY KEY (id);


--
-- Name: asset_files asset_files_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_files
    ADD CONSTRAINT asset_files_pkey PRIMARY KEY (id);


--
-- Name: asset_tags asset_tags_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_tags
    ADD CONSTRAINT asset_tags_pkey PRIMARY KEY (asset_id, tag_id);


--
-- Name: assets assets_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.assets
    ADD CONSTRAINT assets_pkey PRIMARY KEY (id);


--
-- Name: book_details book_details_asset_id_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.book_details
    ADD CONSTRAINT book_details_asset_id_key UNIQUE (asset_id);


--
-- Name: book_details book_details_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.book_details
    ADD CONSTRAINT book_details_pkey PRIMARY KEY (id);


--
-- Name: categories categories_name_media_type_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.categories
    ADD CONSTRAINT categories_name_media_type_key UNIQUE (name, media_type);


--
-- Name: categories categories_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.categories
    ADD CONSTRAINT categories_pkey PRIMARY KEY (id);


--
-- Name: creators creators_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.creators
    ADD CONSTRAINT creators_name_key UNIQUE (name);


--
-- Name: creators creators_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.creators
    ADD CONSTRAINT creators_pkey PRIMARY KEY (id);


--
-- Name: external_ids external_ids_asset_id_source_identifier_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.external_ids
    ADD CONSTRAINT external_ids_asset_id_source_identifier_key UNIQUE (asset_id, source, identifier);


--
-- Name: external_ids external_ids_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.external_ids
    ADD CONSTRAINT external_ids_pkey PRIMARY KEY (id);


--
-- Name: languages languages_code_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.languages
    ADD CONSTRAINT languages_code_key UNIQUE (code);


--
-- Name: languages languages_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.languages
    ADD CONSTRAINT languages_pkey PRIMARY KEY (id);


--
-- Name: managed_secrets managed_secrets_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.managed_secrets
    ADD CONSTRAINT managed_secrets_pkey PRIMARY KEY (id);


--
-- Name: media_ratings media_ratings_asset_id_source_platform_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.media_ratings
    ADD CONSTRAINT media_ratings_asset_id_source_platform_key UNIQUE (asset_id, source_platform);


--
-- Name: media_ratings media_ratings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.media_ratings
    ADD CONSTRAINT media_ratings_pkey PRIMARY KEY (id);


--
-- Name: media_reviews media_reviews_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.media_reviews
    ADD CONSTRAINT media_reviews_pkey PRIMARY KEY (id);


--
-- Name: media_tracks media_tracks_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.media_tracks
    ADD CONSTRAINT media_tracks_pkey PRIMARY KEY (id);


--
-- Name: pipeline_asset_decisions pipeline_asset_decisions_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pipeline_asset_decisions
    ADD CONSTRAINT pipeline_asset_decisions_pkey PRIMARY KEY (id);


--
-- Name: pipeline_jobs pipeline_jobs_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pipeline_jobs
    ADD CONSTRAINT pipeline_jobs_pkey PRIMARY KEY (id);


--
-- Name: pipeline_runs pipeline_runs_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pipeline_runs
    ADD CONSTRAINT pipeline_runs_pkey PRIMARY KEY (id);


--
-- Name: pipeline_task_node_logs pipeline_task_node_logs_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pipeline_task_node_logs
    ADD CONSTRAINT pipeline_task_node_logs_pkey PRIMARY KEY (id);


--
-- Name: pipeline_tasks pipeline_tasks_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pipeline_tasks
    ADD CONSTRAINT pipeline_tasks_pkey PRIMARY KEY (id);


--
-- Name: storage_nodes storage_nodes_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.storage_nodes
    ADD CONSTRAINT storage_nodes_pkey PRIMARY KEY (id);


--
-- Name: storage_routings storage_routings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.storage_routings
    ADD CONSTRAINT storage_routings_pkey PRIMARY KEY (id);


--
-- Name: sys_ops_jobs sys_ops_jobs_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_ops_jobs
    ADD CONSTRAINT sys_ops_jobs_pkey PRIMARY KEY (id);


--
-- Name: sys_ops_tasks sys_ops_tasks_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_ops_tasks
    ADD CONSTRAINT sys_ops_tasks_pkey PRIMARY KEY (id);


--
-- Name: tags tags_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.tags
    ADD CONSTRAINT tags_name_key UNIQUE (name);


--
-- Name: tags tags_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.tags
    ADD CONSTRAINT tags_pkey PRIMARY KEY (id);


--
-- Name: templates templates_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.templates
    ADD CONSTRAINT templates_name_key UNIQUE (name);


--
-- Name: templates templates_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.templates
    ADD CONSTRAINT templates_pkey PRIMARY KEY (id);


--
-- Name: trash_files trash_files_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.trash_files
    ADD CONSTRAINT trash_files_pkey PRIMARY KEY (id);


--
-- Name: pipeline_task_node_logs uk_node_attempt_sequence; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pipeline_task_node_logs
    ADD CONSTRAINT uk_node_attempt_sequence UNIQUE (task_id, task_attempt_no, sequence_no);


--
-- Name: sys_ops_tasks uk_ops_task_job_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_ops_tasks
    ADD CONSTRAINT uk_ops_task_job_key UNIQUE (job_id, task_key);


--
-- Name: storage_routings uk_routing_category_role; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.storage_routings
    ADD CONSTRAINT uk_routing_category_role UNIQUE (media_category, attachment_role);


--
-- Name: pipeline_tasks uk_task_run_filepath; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pipeline_tasks
    ADD CONSTRAINT uk_task_run_filepath UNIQUE (run_id, file_path);


--
-- Name: pipeline_asset_decisions ux_asset_decision; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pipeline_asset_decisions
    ADD CONSTRAINT ux_asset_decision UNIQUE (task_id, decision_id);


--
-- Name: idx_attachment_asset_role; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_attachment_asset_role ON public.asset_attachments USING btree (asset_id, attachment_role);


--
-- Name: idx_node_attempt_run; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_node_attempt_run ON public.pipeline_task_node_logs USING btree (run_id);


--
-- Name: idx_node_attempt_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_node_attempt_status ON public.pipeline_task_node_logs USING btree (status);


--
-- Name: idx_node_attempt_task; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_node_attempt_task ON public.pipeline_task_node_logs USING btree (task_id);


--
-- Name: idx_node_attempt_task_node; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_node_attempt_task_node ON public.pipeline_task_node_logs USING btree (task_id, node_id);


--
-- Name: idx_node_attempt_task_round; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_node_attempt_task_round ON public.pipeline_task_node_logs USING btree (task_id, task_attempt_no);


--
-- Name: idx_ops_task_job_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_ops_task_job_id ON public.sys_ops_tasks USING btree (job_id);


--
-- Name: idx_ops_task_key; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_ops_task_key ON public.sys_ops_tasks USING btree (task_key);


--
-- Name: idx_pipeline_runs_job_created; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_pipeline_runs_job_created ON public.pipeline_runs USING btree (job_id, created_at DESC);


--
-- Name: idx_pipeline_runs_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_pipeline_runs_status ON public.pipeline_runs USING btree (status);


--
-- Name: idx_pipeline_tasks_last_completed_node_id; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_pipeline_tasks_last_completed_node_id ON public.pipeline_tasks USING btree (last_completed_node_id);


--
-- Name: idx_pipeline_tasks_run; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_pipeline_tasks_run ON public.pipeline_tasks USING btree (run_id);


--
-- Name: idx_trash_node_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_trash_node_status ON public.trash_files USING btree (storage_node_id, status);


--
-- Name: ix_asset_decision_run_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_asset_decision_run_status ON public.pipeline_asset_decisions USING btree (run_id, status);


--
-- Name: ix_asset_decision_task_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_asset_decision_task_status ON public.pipeline_asset_decisions USING btree (task_id, status);


--
-- Name: ux_node_attempt_node; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX ux_node_attempt_node ON public.pipeline_task_node_logs USING btree (task_id, node_id, node_attempt_no) WHERE (node_id IS NOT NULL);


--
-- Name: ux_pipeline_runs_active; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX ux_pipeline_runs_active ON public.pipeline_runs USING btree (job_id) WHERE ((status)::text = ANY ((ARRAY['QUEUED'::character varying, 'RUNNING'::character varying, 'CANCELLING'::character varying])::text[]));


--
-- Name: asset_tags fk3r39ui4cs67p6ykvt53ylf2pq; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_tags
    ADD CONSTRAINT fk_asset_tags_tag FOREIGN KEY (tag_id) REFERENCES public.tags(id);


--
-- Name: asset_categories fk8sbkak0fdtace3tmcjtemoc8u; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_categories
    ADD CONSTRAINT fk_asset_categories_category FOREIGN KEY (category_id) REFERENCES public.categories(id);


--
-- Name: asset_attachments fk_attachment_asset; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_attachments
    ADD CONSTRAINT fk_attachment_asset FOREIGN KEY (asset_id) REFERENCES public.assets(id);


--
-- Name: asset_attachments fk_attachment_storage_node; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_attachments
    ADD CONSTRAINT fk_attachment_storage_node FOREIGN KEY (storage_node_id) REFERENCES public.storage_nodes(id);


--
-- Name: sys_ops_tasks fk_ops_task_job; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_ops_tasks
    ADD CONSTRAINT fk_ops_task_job FOREIGN KEY (job_id) REFERENCES public.sys_ops_jobs(id);


--
-- Name: storage_routings fk_routing_storage_node; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.storage_routings
    ADD CONSTRAINT fk_routing_storage_node FOREIGN KEY (primary_node_id) REFERENCES public.storage_nodes(id);


--
-- Name: pipeline_runs fk_run_job; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pipeline_runs
    ADD CONSTRAINT fk_run_job FOREIGN KEY (job_id) REFERENCES public.pipeline_jobs(id);


--
-- Name: pipeline_tasks fk_task_run; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pipeline_tasks
    ADD CONSTRAINT fk_task_run FOREIGN KEY (run_id) REFERENCES public.pipeline_runs(id);


--
-- Name: trash_files fk_trash_storage_node; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.trash_files
    ADD CONSTRAINT fk_trash_storage_node FOREIGN KEY (storage_node_id) REFERENCES public.storage_nodes(id);


--
-- Name: asset_categories fkhxmelg9b5ehex06kfh1uqewow; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_categories
    ADD CONSTRAINT fk_asset_categories_asset FOREIGN KEY (asset_id) REFERENCES public.assets(id);


--
-- Name: asset_tags fkjc1ooahro1bebduo83i24u8j9; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.asset_tags
    ADD CONSTRAINT fk_asset_tags_asset FOREIGN KEY (asset_id) REFERENCES public.assets(id);


--
-- PostgreSQL database dump complete
--
