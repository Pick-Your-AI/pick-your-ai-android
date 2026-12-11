# Glossary

This document explains the words used for the AI-stack planning vocabulary of the Android planning client, and where each term id is defined. It is a draft. Every term id in it uses the form term.area.thing. A REUSE id also exists in the reference dictionary: its definition contains the existing definition verbatim, and it may add up to two sentences about what this repository's source shows. Any other id is a new proposal that the dictionary does not hold yet.

## How to read a row

Each table row has seven columns, one line each:

- **Label**: the word as this repository uses it.
- **Id**: the Knowledge-Base term id.
- **Kind**: WIRE, CLIENT or DELIVERY, as described below.
- **Upper class**: the one upper class the term belongs to, such as Measurement or Status.
- **Definition**: one or two sentences, with the unit where the term has one.
- **Cite**: the repository path and line where the term is defined.
- **Not to confuse with**: the ids of terms that share a word or a value set with this one, or a dash. An id there may be an existing Knowledge-Base dictionary id that this file does not define.

## Kinds of term

- **WIRE**: a term of the frozen v1 contract; its cite is under `contracts/v1/`.
- **CLIENT**: a Kotlin or Android-side name that is not a field of the v1 contract; its definition starts with `[client-side, not a v1 wire term]`.
- **DELIVERY**: a term for tracking project work, such as a work package or an acceptance record, not a product term.

## Areas

Terms are grouped under these areas, in this order:

1. [Build and selection](#build-and-selection)
2. [Catalog and component kinds](#catalog-and-component-kinds)
3. [Models, precision and quantization](#models-precision-and-quantization)
4. [Compute and memory](#compute-and-memory)
5. [Context and tokens](#context-and-tokens)
6. [Price, meter, money and cost](#price-meter-money-and-cost)
7. [Rules, evaluation and quality](#rules-evaluation-and-quality)
8. [Deployment, approval and events](#deployment-approval-and-events)
9. [Evidence and provenance](#evidence-and-provenance)
10. [Security, network and licence](#security-network-and-licence)
11. [Placement (client-side)](#placement-client-side)
12. [Builder answer states (client-side)](#builder-answer-states-client-side)
13. [Local drafts (client-side)](#local-drafts-client-side)
14. [Delivery tracking](#delivery-tracking)

A separate index of where vocabulary lives is planned under #785; until it lands, this file is the index.

This glossary points at the frozen schemas under `contracts/v1/` and does not copy their text beyond short quoted titles, names and patterns; the schemas remain the authority for every field it names.

## Build and selection

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| Build | term.build.build | WIRE | upper.Configuration | The versioned build snapshot object of the frozen v1 contract: one AI stack with an id, a revision, a lifecycle value, objectives, locks, selections and links. Defined at the root of build.schema.json. | contracts/v1/schemas/build.schema.json:222 | term.catalog.snapshot, term.build.local_draft |
| build lifecycle | term.build.lifecycle | WIRE | upper.Status | The lifecycle property of a build, a closed enum with 5 values: draft, validated, ready, deployed and archived. It is a build state, not a catalog item status, and it has no unit. | contracts/v1/schemas/build.schema.json:24 | term.catalog.lifecycle |
| selection | term.build.selection | WIRE | upper.Configuration | One chosen catalog item of a given kind inside a build, identified by selection_id (a reference to the common selection_id definition) and carrying settings for its kind. Its kind enum has 29 values, the same names as the component kinds of the registry. | contracts/v1/schemas/selection.schema.json:8 | term.component.kind |
| Workload | term.build.workload | WIRE | upper.Configuration | The workload_type property, a closed enum with 8 values: chat, completion, rag, agentic, embedding, fine_tuning, batch and multimodal. It sits in the workload requirements of catalog-item.schema.json, next to its modalities list. | contracts/v1/schemas/catalog-item.schema.json:148 | term.component.kind |
| link relation | term.build.link_relation | WIRE | upper.Classification | Typed link between two selections in a build: a closed string enum of 17 values (uses, provided_by, runs_on, served_by, stored_in, indexes_with, reads_from, derived_from, secured_by, evaluated_by, observed_by, deploys_to, trained_on, calls, exposes, feeds, other) on each item of the links array in the frozen v1 build schema. | contracts/v1/schemas/build.schema.json:146 | term.rule.dependency_edge |

## Catalog and component kinds

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| component kind | term.component.kind | WIRE | upper.Classification | A component kind in the canonical registry, identified by one of 29 kind keys (for example workload, model, accelerator and inference_engine). Each kind has a tier, a cardinality and an activation. Defined in the kinds object of component-registry.json. | contracts/v1/schemas/component-registry.json:4 | term.component.tier, term.build.selection, term.build.workload |
| tier | term.component.tier | WIRE | upper.Classification | The layer of a catalog item, a closed enum with 7 values: T0, T1, T2, T3, T4, T5 and T6. It has no unit. Defined on the tier property of catalog-item.schema.json; the registry gives each component kind a tier. | contracts/v1/schemas/catalog-item.schema.json:45 | term.component.kind |
| cardinality | term.component.cardinality | WIRE | upper.Rule | Whether a component kind takes one instance or many. The registry gives the cardinality field of each kind the value one or many: 4 kinds are one and 25 are many. Defined on the cardinality field of each kind in component-registry.json. | contracts/v1/schemas/component-registry.json:7 | term.component.activation |
| activation | term.component.activation | WIRE | upper.Rule | The registry gives the activation field of each component kind one of the values always, non_api, self_hosted and optional. It uses always for 5 kinds, non_api for 1, self_hosted for 3 and optional for 20. Defined on the activation field of each kind in component-registry.json. | contracts/v1/schemas/component-registry.json:8 | term.component.cardinality |
| CatalogItem | term.catalog.item | WIRE | upper.Document | A versioned catalog entry object with kind, tier, status and billing_class properties and a typed spec. Its schema title is Typed catalog item. Defined at the root of catalog-item.schema.json. | contracts/v1/schemas/catalog-item.schema.json:142 | term.catalog.snapshot, term.catalog.lifecycle, term.ref.entity_version |
| catalog item status | term.catalog.lifecycle | WIRE | upper.Status | The status property of a catalog item, a closed enum with 4 values: active, preview, deprecated and retired. It is catalog status, not the build lifecycle. Defined on the status property of catalog-item.schema.json. | contracts/v1/schemas/catalog-item.schema.json:66 | term.build.lifecycle, term.catalog.item |
| CatalogSnapshot | term.catalog.snapshot | WIRE | upper.Document | A versioned catalog snapshot object with schema_version, id, revision, captured_at and a list of at least one catalog item. Its schema title is Versioned catalog snapshot. Defined in catalog-snapshot.schema.json. | contracts/v1/schemas/catalog-snapshot.schema.json:35 | term.build.build, term.catalog.item, term.build.snapshot |
| entity_ref | term.ref.entity_version | WIRE | upper.Identifier | A generic object reference with an id property (a common id reference) and a version property (a string of at least one character). Defined as entity_ref in common.schema.json; the schema does not say which kind it refers to. | contracts/v1/schemas/common.schema.json:52 | term.catalog.item |
| model_provider | term.provider.model_publisher | WIRE | upper.Agent | The component kind model_provider in the registry: a publisher of a model or an API serving provider, not necessarily host. Its note is in the model_provider entry of component-registry.json. | contracts/v1/schemas/component-registry.json:17 | term.provider.host |
| hosting_platform | term.provider.host | WIRE | upper.Offering | The component kind hosting_platform in the registry: an infrastructure platform offered or owned, with cardinality many and activation non_api. Defined in the hosting_platform entry of component-registry.json. | contracts/v1/schemas/component-registry.json:35 | term.provider.model_publisher, term.compute.sku |
| inference engine | term.engine.inference_engine | WIRE | upper.Artifact | Software that loads an artifact and serves generation (e.g. llama.cpp, vLLM, MLX). In the frozen v1 registry it is the inference_engine kind of component-registry.json, with activation self_hosted. | contracts/v1/schemas/component-registry.json:53 | term.compute.backend |
| similarity metric | term.embedding.similarity_metric | WIRE | upper.Classification | Function comparing vectors, from a closed list (cosine, dot, l2). 'Metric' here never means an evaluation score. In this repo's frozen v1 selection schema, the similarity_metric property at contracts/v1/schemas/selection.schema.json:403 lists cosine, dot and euclidean. | contracts/v1/schemas/selection.schema.json:403 | - |
| embedding dimensions | term.embedding.dimensions | WIRE | upper.Measurement | Length of the vector an embedding model outputs; must equal the vector index dimension. In this repo's frozen v1 catalog item schema, embedding_dimensions is an integer with minimum 1, at contracts/v1/schemas/catalog-item.schema.json:803. | contracts/v1/schemas/catalog-item.schema.json:803 | - |

## Models, precision and quantization

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| model release | term.model.release | WIRE | upper.Artifact | One specific published model within a family, with fixed parameter count and context window (e.g. Qwen3-32B). Capabilities such as context window belong here. The frozen v1 catalog holds its context window and other fields in the spec_model object of catalog-item.schema.json, and that object has no parameter-count property. | contracts/v1/schemas/catalog-item.schema.json:272 | term.model.artifact, term.model.type, term.model.fine_tuned |
| model_type | term.model.type | WIRE | upper.Classification | The model_type property of a catalog model, a closed enum with 4 values: generative, multimodal, reranker and embedding. It classifies a model and is not a model release. Defined in spec_model of catalog-item.schema.json. | contracts/v1/schemas/catalog-item.schema.json:281 | term.model.release |
| fine_tuned_model | term.model.fine_tuned | WIRE | upper.Artifact | The component kind fine_tuned_model in the registry. Its registry note says a derived model requires a traceable base, dataset, and training path. Defined in the fine_tuned_model entry of component-registry.json. | contracts/v1/schemas/component-registry.json:143 | term.model.release |
| training method | term.training.method | WIRE | upper.Classification | The fine-tuning method setting, a closed enum with 6 values: sft, lora, qlora, dpo, full_finetune and distillation. Defined as the method property in settings_training_framework of selection.schema.json. | contracts/v1/schemas/selection.schema.json:558 | - |
| modality | term.modality.type | WIRE | upper.Classification | One data type a workload or model accepts or produces, a closed enum with 5 values: text, image, audio, video and structured. Defined in the modalities items of catalog-item.schema.json; models use the same values in modalities_in and modalities_out. | contracts/v1/schemas/catalog-item.schema.json:161 | - |
| weight precision | term.precision.weight | WIRE | upper.Classification | The numeric type used to store weights, named by scheme (e.g. fp16, bf16, int8, q4_k_m). '4-bit' alone is ambiguous and must resolve to a named scheme. The frozen v1 settings_model precision enum (contracts/v1/schemas/selection.schema.json:149) has 7 values: fp32, tf32, bf16, fp16, fp8, int8 and int4. | contracts/v1/schemas/selection.schema.json:149 | term.model.format, term.precision.bits_per_weight, term.precision.kv_cache, term.model.quantization_method |
| quantization method | term.model.quantization_method | WIRE | upper.Classification | Weight quantization method set in the inference engine settings: a closed string enum of 6 values (none, awq, gptq, gguf, bitsandbytes, other) in the frozen v1 selection schema. The enum has no unit. | contracts/v1/schemas/selection.schema.json:304 | term.precision.weight |
| KV cache precision | term.precision.kv_cache | WIRE | upper.Classification | Numeric precision of the attention key and value cache, set in the context policy settings: a closed string enum of 6 values (fp32, bf16, fp16, fp8, int8, int4) in the frozen v1 selection schema. It does not include tf32 and has no unit. | contracts/v1/schemas/selection.schema.json:203 | term.precision.weight, term.memory.kv_cache_bytes |
| access mode | term.model.access_mode | WIRE | upper.Classification | How a model is consumed, set in the model settings: a closed string enum of 2 values, api and weights, in the frozen v1 selection schema. It does not name who runs the model. | contracts/v1/schemas/selection.schema.json:163 | term.deployment.serving_mode |

## Compute and memory

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| accelerator | term.compute.accelerator | WIRE | upper.Artifact | One physical compute device model (e.g. NVIDIA RTX 5090). Not a cloud instance. In the frozen v1 catalog it is the spec_accelerator object of catalog-item.schema.json, with vram_gb, backends, precisions and rated_power_w. | contracts/v1/schemas/catalog-item.schema.json:469 | term.compute.sku |
| compute SKU | term.compute.sku | WIRE | upper.Offering | A rentable or buyable machine configuration: host plus accelerator model plus accelerator count, in a region. In the frozen v1 catalog it is the spec_compute_profile object of catalog-item.schema.json, with accelerator_count, cpu_cores, ram_gb and disk_gb. | contracts/v1/schemas/catalog-item.schema.json:552 | term.compute.accelerator, term.provider.host |
| weights-only minimum VRAM | term.memory.weights_min_vram_gb | WIRE | upper.Measurement | Minimum weights-only VRAM figure for a model, set in the catalog item schema: a number with minimum 0 in the frozen v1 schema. The schema gives no unit property and no description for this field. | contracts/v1/schemas/catalog-item.schema.json:389 | term.memory.device_vram_gb, term.memory.required_vram_gb |
| device VRAM | term.memory.device_vram_gb | WIRE | upper.Measurement | Dedicated memory on one accelerator device. The frozen v1 field vram_gb in the accelerator spec is a number with minimum 0, and the schema states no unit for it (contracts/v1/schemas/catalog-item.schema.json:490). | contracts/v1/schemas/catalog-item.schema.json:490 | term.memory.unified_gb, term.memory.total_selected_vram_gb, term.memory.system_ram_gb, term.memory.weights_min_vram_gb, term.memory.required_vram_gb, term.memory.peak_per_device_vram_gb, term.compute.min_selected_device_vram_gb |
| resource estimate entry | term.estimate.resource | WIRE | upper.Measurement | One entry of the estimates array in a resource estimate document: an object with metric, value, unit, estimator_id, estimator_version, confidence, source_uri, assumptions and selection_ids in the frozen v1 schema. The document title carries the version pin; each entry carries one estimated value. | contracts/v1/schemas/resource-estimate.schema.json:23 | term.memory.required_vram_gb, term.cost.estimate |
| estimated required VRAM | term.memory.required_vram_gb | WIRE | upper.Measurement | Estimated accelerator memory to serve an artifact: weights plus KV cache plus engine overhead, under stated settings. In the frozen v1 resource estimate schema this is the metric inference.estimated_required_vram_gb (contracts/v1/schemas/resource-estimate.schema.json:30). | contracts/v1/schemas/resource-estimate.schema.json:30 | term.memory.device_vram_gb, term.memory.peak_per_device_vram_gb, term.memory.weights_min_vram_gb, term.estimate.resource |
| estimated peak per-device VRAM | term.memory.peak_per_device_vram_gb | WIRE | upper.Measurement | Estimated peak accelerator memory per device: the metric inference.estimated_peak_per_device_vram_gb in the frozen v1 resource estimate schema. The unit is the estimate unit property, and the schema does not pair each metric with a single unit. | contracts/v1/schemas/resource-estimate.schema.json:31 | term.memory.required_vram_gb, term.memory.device_vram_gb |
| estimated tokens per second | term.inference.tokens_per_second | WIRE | upper.Measurement | Estimated inference throughput: the metric inference.estimated_tokens_per_second in the frozen v1 resource estimate schema. The unit is the estimate unit property, whose values include tokens_per_second. | contracts/v1/schemas/resource-estimate.schema.json:32 | - |
| estimated GPU power | term.compute.gpu_power_w | WIRE | upper.Measurement | Estimated GPU power draw: the metric compute.estimated_gpu_power_w in the frozen v1 resource estimate schema. The unit is the estimate unit property, whose values include watt. | contracts/v1/schemas/resource-estimate.schema.json:33 | - |
| estimated training GPU hours | term.training.gpu_hours | WIRE | upper.Measurement | Estimated training compute in GPU hours: the metric training.estimated_gpu_hours in the frozen v1 resource estimate schema. The unit is the estimate unit property, whose values include gpu_hour. | contracts/v1/schemas/resource-estimate.schema.json:34 | - |
| resource estimate confidence | term.estimate.verification | WIRE | upper.Status | Grade of a resource estimate: the confidence property, a closed string enum of 4 values (verified, calibrated, estimated, unverified) in the frozen v1 resource estimate schema. It is a separate scale from the cost confidence grade (high, medium, low). | contracts/v1/schemas/resource-estimate.schema.json:59 | term.evidence.verification_status, term.cost.confidence |
| total selected VRAM | term.memory.total_selected_vram_gb | WIRE | upper.Measurement | Sum of device VRAM across all accelerators in a selection. Usable as one pool only with tensor/pipeline parallelism. In the frozen v1 ruleset operand metrics this is compute.total_selected_vram_gb (contracts/v1/schemas/ruleset.schema.json:145). | contracts/v1/schemas/ruleset.schema.json:145 | term.memory.device_vram_gb, term.compute.min_selected_device_vram_gb |
| minimum selected device VRAM | term.compute.min_selected_device_vram_gb | WIRE | upper.Measurement | Minimum device VRAM across the accelerators in a selection: the operand metric compute.min_selected_device_vram_gb in the frozen v1 ruleset schema. The schema gives no description; the metric name indicates a minimum across the selected devices. | contracts/v1/schemas/ruleset.schema.json:146 | term.memory.device_vram_gb, term.memory.total_selected_vram_gb |

## Context and tokens

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| context_policy | term.context.policy | WIRE | upper.Rule | The component kind context_policy in the registry: user-selected context and output reservations, with cardinality one and the settings_context_policy object in selection.schema.json. Defined in the context_policy entry of component-registry.json. | contracts/v1/schemas/component-registry.json:29 | term.context.policy_total_cap_tokens, term.context.truncation_strategy |
| truncation_strategy | term.context.truncation_strategy | WIRE | upper.Rule | The truncation_strategy property of settings_context_policy in selection.schema.json, a closed enum of 4 values: reject, truncate_oldest, summarize and sliding_window. The schema gives no description of the values. | contracts/v1/schemas/selection.schema.json:192 | term.context.policy |
| context window | term.context.window_tokens | WIRE | upper.Measurement | The maximum number of tokens (prompt plus generated output) a model release accepts in a single request, as published by the model provider. The frozen v1 field is context_window_tokens, an integer with a minimum of 1, in spec_model of catalog-item.schema.json. | contracts/v1/schemas/catalog-item.schema.json:320 | term.context.requested_tokens, term.context.policy_total_cap_tokens, term.memory.kv_cache_bytes, term.model.max_output_tokens |
| max output tokens | term.model.max_output_tokens | WIRE | upper.Measurement | The largest number of tokens a model release will generate in one response, as published by the provider. The frozen v1 field is max_output_tokens, an integer with a minimum of 1, in spec_model of catalog-item.schema.json. | contracts/v1/schemas/catalog-item.schema.json:324 | term.context.reserved_output_tokens, term.context.window_tokens, term.context.output_cap_tokens |
| reserved output tokens | term.context.reserved_output_tokens | WIRE | upper.Measurement | Tokens a selection sets aside for the model's reply within one request. The frozen v1 selection schema also has reserved_output_tokens, an integer with a minimum of 0, in settings_context_policy of contracts/v1/schemas/selection.schema.json:188. The Kotlin enum Cd11ContextField has an entry of the same name (core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:90). | contracts/v1/schemas/selection.schema.json:188 | term.model.max_output_tokens, term.context.input_tokens |
| input tokens | term.context.input_tokens | CLIENT | upper.Measurement | [client-side, not a v1 wire term] The input-token field of a context budget, held as a range of positive token counts with lower and upper bounds. Defined as INPUT_TOKENS in the Cd11ContextField enum, with the field name input_tokens. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:89 | term.context.requested_tokens, term.context.reserved_output_tokens, term.context.input_cap_tokens |
| output cap tokens | term.context.output_cap_tokens | CLIENT | upper.Measurement | [client-side, not a v1 wire term] The output-cap field of a context budget: a non-negative token count, or unresolved, where an unresolved value is never treated as zero. Defined as OUTPUT_CAP_TOKENS in the Cd11ContextField enum. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:90 | term.model.max_output_tokens |
| shared cap tokens | term.context.shared_cap_tokens | CLIENT | upper.Measurement | [client-side, not a v1 wire term] The shared-cap field of a context budget: a positive token count, or unresolved. The budget holds it alongside the semantics value, which is shared, separate or unknown. Defined as SHARED_CAP_TOKENS in the Cd11ContextField enum. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:91 | term.context.budget_semantics |
| input cap tokens | term.context.input_cap_tokens | CLIENT | upper.Measurement | [client-side, not a v1 wire term] The input-cap field of a context budget: a positive token count, or unresolved. Defined as INPUT_CAP_TOKENS in the Cd11ContextField enum. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:91 | term.context.input_tokens |
| context policy limit | term.context.policy_total_cap_tokens | CLIENT | upper.Measurement | [client-side, not a v1 wire term] A ceiling on tokens per request imposed by the operator's own policy, independent of the model's capability. Defined as POLICY_TOTAL_CAP_TOKENS in the Cd11ContextField enum, a non-negative count or unresolved. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:92 | term.context.window_tokens, term.context.policy |
| budget semantics | term.context.budget_semantics | CLIENT | upper.Rule | [client-side, not a v1 wire term] The semantics value of a context budget, a closed enum of 3 values: shared, separate and unknown. Defined as ContextSemantics; the budget's semantics field holds one of these values. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:11 | term.context.shared_cap_tokens |
| requested tokens | term.context.requested_tokens | WIRE | upper.Measurement | The total tokens a build plans to send and reserve for one request: prompt tokens plus reserved output tokens. In the frozen v1 ruleset operand metrics this is context.total_requested_tokens (contracts/v1/schemas/ruleset.schema.json:144). | contracts/v1/schemas/ruleset.schema.json:144 | term.context.window_tokens, term.context.input_tokens |

## Price, meter, money and cost

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| price rate | term.price.rate | WIRE | upper.Offering | One line item of the rates array in a pricebook document (the root object with schema_version, id, revision, captured_at and rates). Each line carries the item id, catalog item version, meter, region, unit price, validity dates, provenance, conditions and price type. | contracts/v1/schemas/pricebook.schema.json:20 | term.price.meter, term.price.price_type |
| billing meter | term.price.meter | WIRE | upper.Offering | Billing meter of a rate line: a closed string enum of 13 values (input_tokens_1m, output_tokens_1m, cached_input_tokens_1m, embedding_tokens_1m, request, gpu_hour, cpu_hour, storage_gb_month, vector_gb_month, agent_run, seat_month, license_month, one_time) in the frozen v1 pricebook schema. The schema gives no description of the values. | contracts/v1/schemas/pricebook.schema.json:36 | term.price.rate |
| price type | term.price.price_type | WIRE | upper.Offering | Origin of a rate: a closed string enum of 3 values (list, contract, estimate) in the frozen v1 pricebook schema. The schema gives no description of the values. | contracts/v1/schemas/pricebook.schema.json:75 | term.price.billing_class, term.price.rate |
| billing class | term.price.billing_class | WIRE | upper.Offering | How a catalog item is billed: a closed string enum of 4 values (free, included, metered, unknown) in the frozen v1 catalog item schema. The schema gives no description; the pricing notes in contracts/v1/docs/PRICING_AND_GATES.md:5 state that unknown is not zero cost. | contracts/v1/schemas/catalog-item.schema.json:77 | term.price.price_type |
| money | term.price.money | WIRE | upper.Measurement | Money value: an object with amount, a non-negative base-10 decimal string with up to 12 fraction digits, and currency, a string of three uppercase letters. The frozen v1 schema checks the currency pattern only and does not test it against a currency code list. | contracts/v1/schemas/common.schema.json:31 | term.cost.monthly_total |
| cost estimate | term.cost.estimate | WIRE | upper.Measurement | A cost estimate document for one build revision and pricebook: the root object (estimated_at, period_days, currency, subtotal, tax, total, coverage and unpriced_selection_ids) holds an array of line items, each with quantity, unit price, amount, method and confidence, in the frozen v1 cost estimate schema. | contracts/v1/schemas/cost-estimate.schema.json:4 | term.cost.monthly_total, term.estimate.resource |
| cost coverage | term.cost.coverage | WIRE | upper.Status | Pricing coverage of a cost estimate: a closed string enum of 3 values (complete, partial, unknown) in the frozen v1 cost estimate schema. The schema gives no description of the values; unpriced_selection_ids is a related root field. | contracts/v1/schemas/cost-estimate.schema.json:122 | term.cost.confidence |
| cost method | term.cost.method | WIRE | upper.Classification | How a cost line was derived: a closed string enum of 4 values (measured, workload_projection, vendor_quote, manual_override) on each line item in the frozen v1 cost estimate schema. The schema gives no description of the values. | contracts/v1/schemas/cost-estimate.schema.json:75 | term.cost.confidence |
| cost confidence | term.cost.confidence | WIRE | upper.Status | Confidence grade of a cost line: a closed string enum of 3 values (high, medium, low) on each line item in the frozen v1 cost estimate schema. It is a separate scale from the resource estimate grade (verified, calibrated, estimated, unverified). | contracts/v1/schemas/cost-estimate.schema.json:84 | term.estimate.verification, term.cost.coverage, term.cost.method |
| estimated monthly cost | term.cost.monthly_total | WIRE | upper.Offering | Estimated total spend per month for a build from the pricebook, in a stated currency. In the frozen v1 ruleset operand metrics this is cost.monthly_total_amount (contracts/v1/schemas/ruleset.schema.json:150). | contracts/v1/schemas/ruleset.schema.json:150 | term.cost.monthly_budget, term.price.money, term.cost.estimate |

## Rules, evaluation and quality

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| compatibility rule | term.rule.compatibility_rule | WIRE | upper.Rule | One rule in a ruleset document (the root object with id, version and published_at): an item of the rules array with id, severity, applies_when, assert, on_unknown, message, remediation and affected_kinds in the frozen v1 ruleset schema. The rule is the line item; the ruleset is the versioned root document. | contracts/v1/schemas/ruleset.schema.json:19 | term.rule.dependency_edge |
| rule severity | term.rule.severity | WIRE | upper.Classification | Severity of a rule: a closed string enum of 3 values (error, warning, info) in the frozen v1 ruleset schema. The same three values also form the severity enum of an evaluation finding (contracts/v1/schemas/evaluation-report.schema.json:73). | contracts/v1/schemas/ruleset.schema.json:28 | term.rule.outcome |
| on unknown | term.rule.on_unknown | WIRE | upper.Rule | Behaviour of a rule when a condition is unknown: a closed string enum of 3 values (block, review, defer) in the frozen v1 ruleset schema. The schema gives no description of the values. | contracts/v1/schemas/ruleset.schema.json:42 | term.rule.outcome |
| mutating tool count | term.agent.mutating_tool_count | WIRE | upper.Measurement | The operand metric tools.mutating_count in the frozen v1 ruleset schema; the name suggests a count of mutating tools, and the schema gives no description and no unit. | contracts/v1/schemas/ruleset.schema.json:149 | - |
| dependency edge | term.rule.dependency_edge | WIRE | upper.Rule | One typed edge in a dependency graph document (the root object with id and revision, and an edges array): an item with a dependent_kind, a relationship (requires, constrains, informs or produces) and an activation condition, in the frozen v1 dependency graph schema. | contracts/v1/schemas/dependency-graph.schema.json:17 | term.rule.compatibility_rule, term.build.link_relation |
| compatibility evaluation report | term.report.compatibility | WIRE | upper.Document | Evaluation report of one build revision against a ruleset and a dependency graph: the root object holds the ruleset and dependency graph references, a result, a deployment readiness and an array of findings, in the frozen v1 evaluation report schema. | contracts/v1/schemas/evaluation-report.schema.json:2 | term.report.result, term.report.deployment_readiness, term.eval.quality_run |
| report result | term.report.result | WIRE | upper.Status | Whole-report result of an evaluation: a closed string enum of 3 values (valid, invalid, indeterminate) in the frozen v1 evaluation report schema. It is not the per-rule outcome and not the deployment readiness. | contracts/v1/schemas/evaluation-report.schema.json:39 | term.rule.outcome, term.report.deployment_readiness, term.report.compatibility |
| rule outcome | term.rule.outcome | WIRE | upper.Status | Outcome of one rule in an evaluation finding: a closed string enum of 4 values (pass, fail, unknown, skipped) on each item of the findings array in the frozen v1 evaluation report schema. The schema gives no description of the values. | contracts/v1/schemas/evaluation-report.schema.json:64 | term.rule.on_unknown, term.report.result, term.rule.severity, term.compatibility.candidate_verdict |
| quality evaluation run | term.eval.quality_run | WIRE | upper.Activity | One quality evaluation run for a build revision: the root object holds an evaluation suite selection id, start and finish times, a status (passed, failed or incomplete: 3 values), evaluator version, dataset revision, sample size and an array of measurements, each with metric, observed value, threshold, comparator and unit, in the frozen v1 schema. | contracts/v1/schemas/quality-evaluation-run.schema.json:2 | term.report.compatibility |
| finding code | term.evaluation.finding_code | WIRE | upper.Identifier | Code that identifies an evaluation finding: a string that must match the pattern ^[A-Z][A-Z0-9_]{2,80}$, that is one upper-case letter followed by 2 to 80 upper-case letters, digits or underscores, in the frozen v1 evaluation report schema. | contracts/v1/schemas/evaluation-report.schema.json:79 | - |
| threshold comparator | term.eval.comparator | WIRE | upper.Rule | Operator that compares a measured value with its threshold in a quality evaluation run. A closed string enum of 5 values: gte, gt, lte, lt, eq. It sits beside the threshold field in the quality evaluation run schema. | contracts/v1/schemas/quality-evaluation-run.schema.json:63 | - |

## Deployment, approval and events

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| deployment mode | term.deployment.mode | WIRE | upper.Classification | The mode of a deployment-mode entry, a closed enum with 4 values: api, managed, self_hosted and hybrid. It is a different field from the selection serving_mode setting, whose enum has the values api and weights. Defined in spec_deployment_mode of catalog-item.schema.json. | contracts/v1/schemas/catalog-item.schema.json:220 | term.deployment.serving_mode |
| deployment readiness | term.report.deployment_readiness | WIRE | upper.Status | Deployment readiness field of an evaluation report: a closed string enum of 3 values (ready, blocked, needs_review) in the frozen v1 evaluation report schema. The schema does not say how the value is derived. | contracts/v1/schemas/evaluation-report.schema.json:47 | term.report.result, term.report.compatibility |
| deployment manifest | term.deploy.manifest | WIRE | upper.Document | The root object of the deployment manifest schema: a deployment record for one build revision, keyed by build_id and build_revision. Its approvals, rollout strategy and status are fields of this object. | contracts/v1/schemas/deployment-manifest.schema.json:2 | - |
| manifest status | term.deploy.manifest_status | WIRE | upper.Status | Lifecycle state of a deployment manifest: a closed enum of 5 values, proposed, approved, rejected, deployed and rolled_back, in the status property of the deployment manifest schema. | contracts/v1/schemas/deployment-manifest.schema.json:88 | - |
| approval decision | term.approval.decision | WIRE | upper.Status | The decision one approver records on a deployment manifest: a closed enum of 3 values, approved, rejected and pending, in the decision field of each approvals item. | contracts/v1/schemas/deployment-manifest.schema.json:43 | - |
| approval scope | term.approval.scope | WIRE | upper.Role | The review area that one approval covers on a deployment manifest: a closed enum of 4 values, security, owner, finance and compliance, in the scope field of each approvals item. | contracts/v1/schemas/deployment-manifest.schema.json:54 | - |
| rollout strategy | term.deploy.rollout_strategy | WIRE | upper.Classification | How a deployment manifest rolls out a build: a closed enum of 4 values, canary, blue_green, rolling and manual, in the rollout_strategy property of the deployment manifest schema. | contracts/v1/schemas/deployment-manifest.schema.json:72 | - |
| event type | term.event.type | WIRE | upper.Activity | The kind of a domain event: a closed enum of 13 values, such as build.created, build.cost.estimated and build.deployed, in the type property of the event schema. | contracts/v1/schemas/event.schema.json:11 | - |
| event subject type | term.event.subject_type | WIRE | upper.Classification | The kind of record an event is about: a closed enum of 5 values, build, catalog_item, catalog_snapshot, ruleset and pricebook, in the subject_type property of the event schema. | contracts/v1/schemas/event.schema.json:32 | - |
| deployment environment | term.deploy.environment | WIRE | upper.Classification | The target environment of a deployment setting: a closed enum of 3 values, development, staging and production, in the environment property of the selection schema deployment target settings. | contracts/v1/schemas/selection.schema.json:688 | term.deployment.serving_mode |

## Evidence and provenance

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| provenance | term.evidence.provenance | WIRE | upper.Evidence | The record of where a fact came from: an object with source_uri, checked_at, verification_status and notes. checked_at and verification_status are required. It is defined in the common schema. | contracts/v1/schemas/common.schema.json:69 | - |
| verification status | term.evidence.verification_status | WIRE | upper.Status | The verification grade of a provenance record: a closed enum of 4 values, verified, user_supplied, estimated and unverified, in the verification_status property of the common schema. Three of these values (verified, estimated and unverified) also appear in the confidence enum of resource estimates; user_supplied does not. | contracts/v1/schemas/common.schema.json:80 | term.estimate.verification |
| evidence freshness | term.evidence.freshness | CLIENT | upper.Scope | [client-side, not a v1 wire term] How the date of an evidence fact is qualified: a sealed set of 3 cases, VersionPinned (which does not expire), AsOf (with a captured date) and DateUnavailable (with no date). | core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt:46 | - |
| source check | term.evidence.source_check | CLIENT | upper.Status | [client-side, not a v1 wire term] Whether an evidence source has been checked: a closed enum of 2 values, NOT_ESTABLISHED and CHECKED. Source checking and independent support are separate; neither implies the other. | core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt:19 | term.evidence.independent_support |
| independent support | term.evidence.independent_support | CLIENT | upper.Status | [client-side, not a v1 wire term] Whether an independent receiving assessment supports an evidence claim: a closed enum of 3 values, NOT_ESTABLISHED, CORROBORATED and REPRODUCED. It is separate from the source check. | core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt:18 | term.evidence.source_check |

## Security, network and licence

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| data_classification | term.data.classification | WIRE | upper.Classification | The data sensitivity level of a build, a closed enum with 4 values: public, internal, confidential and restricted. The schema names the levels only and gives no rule behaviour for them. Defined on the data_classification property of build.schema.json. | contracts/v1/schemas/build.schema.json:70 | term.objective.required_input |
| secret reference | term.security.secret_ref | WIRE | upper.Identifier | An opaque pointer to a secret held in a secret manager, written as a secret:// string that matches a fixed pattern. The pointer is never the credential itself. It is defined in the common schema. | contracts/v1/schemas/common.schema.json:47 | - |
| guardrail enforcement | term.guardrail.enforcement | WIRE | upper.Rule | The enforcement action of a guardrail setting: a closed enum of 4 values, audit, block, redact and escalate, in the enforcement property of the selection schema guardrail settings. | contracts/v1/schemas/selection.schema.json:648 | term.guardrail.failure_action |
| guardrail failure action | term.guardrail.failure_action | WIRE | upper.Rule | The behavior set for a guardrail failure: a closed enum of 2 values, fail_closed and fail_open, in the failure_action property of the selection schema guardrail settings. | contracts/v1/schemas/selection.schema.json:657 | term.guardrail.enforcement |
| network isolation | term.network.isolation | WIRE | upper.Classification | The network exposure level in the selection settings: a closed enum of 3 values, public, private and air_gapped, in the network_isolation property of the selection schema. | contracts/v1/schemas/selection.schema.json:230 | - |
| authentication method | term.security.auth_method | WIRE | upper.Classification | An authentication method a provider supports. The supported_auth array of the catalog item schema holds items that are a closed enum of 4 values: api_key, oauth2, service_account and none. | contracts/v1/schemas/catalog-item.schema.json:257 | - |
| license terms | term.license.terms | WIRE | upper.Rule | The license object of a catalog item: spdx_id as a string, and commercial_use_allowed and self_hosting_allowed as booleans. It is defined in the catalog item schema. | contracts/v1/schemas/catalog-item.schema.json:104 | - |

## Placement (client-side)

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| placement role | term.placement.role | CLIENT | upper.Role | [client-side, not a v1 wire term] The role a bound component plays in a placement: a closed enum of 5 values, host, device, serving_engine, base_artifact and speculative_draft. Each value maps to one link relation: host and device to runs_on, serving_engine to served_by, base_artifact to derived_from, speculative_draft to feeds. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementBindings.kt:3 | - |
| placement outcome | term.placement.outcome | CLIENT | upper.Status | [client-side, not a v1 wire term] The result of one placement check: a closed enum of 4 values, PASS, FAIL, UNKNOWN and SKIPPED. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementResults.kt:5 | - |
| placement reason | term.placement.reason | CLIENT | upper.Classification | [client-side, not a v1 wire term] The reason attached to a placement check result: a closed enum of 19 values, for example UNKNOWN_CAPACITY and OVER_UPPER_BOUND_BUDGET. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementResults.kt:10 | - |
| coverage mode | term.placement.coverage_mode | CLIENT | upper.Classification | [client-side, not a v1 wire term] The coverage accounting mode of a placement memory record: a closed enum of 2 values, CONSERVATIVE_ALL_RESIDENT and QUALIFIED_SCENARIOS. It is separate from the COVERAGE value of the placement rule enum. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementMemoryRecords.kt:5 | term.placement.rule |
| placement device | term.placement.device | CLIENT | upper.Artifact | [client-side, not a v1 wire term] A device record in a placement, holding an id, a selection reference and a pool reference. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementMemoryRecords.kt:60 | term.placement.memory_pool |
| placement memory pool | term.placement.memory_pool | CLIENT | upper.Measurement | [client-side, not a v1 wire term] A physical memory pool record in a placement, holding an id, an address space, a partition, a tenancy, device ids and a budget. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementMemoryRecords.kt:73 | term.placement.device |
| placement allocation | term.placement.allocation | CLIENT | upper.Measurement | [client-side, not a v1 wire term] One actual storage extent in a placement memory pool: an allocation record with a pool reference, consumer ids, an extent, a non-overlap answer, a term and a method. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementMemoryRecords.kt:149 | term.placement.residency |
| placement residency | term.placement.residency | CLIENT | upper.Status | [client-side, not a v1 wire term] Whether one placement allocation is resident or excluded: a residency record for one allocation id, whose answer is a closed enum of 2 values, resident and excluded (RESIDENCY schema at core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementAnswers.kt:21). | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementAnswers.kt:21 | term.placement.allocation |
| placement operator | term.placement.operator | CLIENT | upper.Role | [client-side, not a v1 wire term] Who operates a placement runtime: a closed enum of 2 values, self and provider, in the operator answer schema. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementAnswers.kt:25 | term.placement.capacity |
| placement capacity | term.placement.capacity | CLIENT | upper.Offering | [client-side, not a v1 wire term] How capacity is provisioned for a placement runtime: a closed enum of 3 values, shared, reserved_throughput and dedicated_instances, in the capacity answer schema. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementAnswers.kt:26 | term.placement.operator |
| placement rule | term.placement.rule | CLIENT | upper.Classification | [client-side, not a v1 wire term] The domain of one placement check: a closed enum of 11 values, including DEPLOYMENT, LOCAL_HARDWARE, REMOTE_CAPACITY, MEMORY_POOL and COVERAGE. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementResults.kt:6 | term.placement.coverage_mode |

## Builder answer states (client-side)

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| CD1 answer state | term.status.cd1_answer_state | CLIENT | upper.Status | [client-side, not a v1 wire term] The state of one answer in the opt-in CD1 answer profile: a closed enum of 5 values, PROVIDED, UNKNOWN, MISSING, WITHHELD and NOT_APPLICABLE, with lowercase encoded values. The profile is an explicit research profile and not a frozen v1 Build or report reader. | core/src/main/kotlin/ai/pickyour/core/evidence/answers/Cd1Answers.kt:13 | term.status.cd11_answer_state |
| CD11 answer state | term.status.cd11_answer_state | CLIENT | upper.Status | [client-side, not a v1 wire term] The state of one answer in the CD11 context fields: a closed enum of 5 values, PROVIDED, UNKNOWN, MISSING, WITHHELD and NOT_APPLICABLE, each with a lowercase string value. | core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:83 | term.status.cd1_answer_state |
| candidate verdict | term.compatibility.candidate_verdict | CLIENT | upper.Status | [client-side, not a v1 wire term] The verdict for one candidate option in one slot: a closed enum of 3 values, COMPATIBLE, INCOMPATIBLE and UNKNOWN. A verdict is qualified by its candidate, slot and the profile name (PROFILE at core/src/main/kotlin/ai/pickyour/core/evaluation/CompatibleOptions.kt:65). | core/src/main/kotlin/ai/pickyour/core/evaluation/CompatibleOptions.kt:19 | term.rule.outcome |
| required objective input | term.objective.required_input | CLIENT | upper.Rule | [client-side, not a v1 wire term] One of the three objective inputs a draft can be missing: a closed enum of 3 values, REGION, CURRENCY and DATA_CLASSIFICATION, with the keys region, currency and data_classification. Answering all three does not establish overall draft completeness. | core/src/main/kotlin/ai/pickyour/core/preview/PreviewObjectiveGuidance.kt:6 | term.data.classification |

## Local drafts (client-side)

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| local draft | term.build.local_draft | CLIENT | upper.Configuration | [client-side, not a v1 wire term] An on-device saved planning draft: one local draft for each existing, durably provisioned app-private directory. Its revisions are immutable and content-addressed. | core/src/main/kotlin/ai/pickyour/core/drafts/LocalDraftStore.kt:89 | term.build.build, term.build.snapshot |
| local snapshot | term.build.snapshot | CLIENT | upper.Document | [client-side, not a v1 wire term] A retained snapshot kept in a local snapshot archive: a complete immutable bundle file, activated by an immutable index, in a directory separate from every source draft. The archive limit maxSnapshots must be from 1 to 32, with a default of 32. | core/src/main/kotlin/ai/pickyour/core/drafts/LocalSnapshotArchive.kt:35 | term.build.local_draft, term.catalog.snapshot |
| draft storage state | term.draft.storage_state | CLIENT | upper.Status | [client-side, not a v1 wire term] The storage state of a planning draft form: a closed enum of 5 values, LOADING, UNAVAILABLE, UNSAVED, SAVED and PENDING_EDITS. | preview/src/main/kotlin/ai/pickyour/android/preview/T6PlanningSection.kt:12 | term.draft.storage_failure |
| optional tier activation | term.draft.activation | CLIENT | upper.Status | [client-side, not a v1 wire term] The activation state of an optional tier (T3, T4 or T5) in a local draft: a closed enum of 3 values, ENABLED, DISABLED and UNKNOWN. | core/src/main/kotlin/ai/pickyour/core/drafts/DraftHistory.kt:12 | - |
| draft storage failure | term.draft.storage_failure | CLIENT | upper.Classification | [client-side, not a v1 wire term] The reason a local draft load or save failed: a closed enum of 6 values, BUSY, IO_FAILURE, CORRUPT, UNSUPPORTED_VERSION, LIMIT_EXCEEDED and CANCELLED. | core/src/main/kotlin/ai/pickyour/core/drafts/LocalDraftStore.kt:51 | term.draft.storage_state |

## Delivery tracking

| Label | Id | Kind | Upper class | Definition | Cite | Not to confuse with |
| --- | --- | --- | --- | --- | --- | --- |
| bug report | term.support.bug_report | DELIVERY | upper.WorkItem | A public GitHub issue form for reproducible Android preview behavior, written with safe synthetic inputs. It is a public issue template, not in-app support. | .github/ISSUE_TEMPLATE/android-bug.yml:1 | - |
| evidence correction | term.support.evidence_correction | DELIVERY | upper.WorkItem | A public GitHub issue form that asks for review of a public claim, source, recorded price or evidence presentation. The form is public, and the app uploads nothing through it. | .github/ISSUE_TEMPLATE/android-evidence-correction.yml:1 | - |
| delivery project | term.delivery.project | DELIVERY | upper.WorkItem | A GitHub organization project board linked from the repository README. | README.md:52 | - |
| work package | term.delivery.work_package | DELIVERY | upper.WorkItem | A numbered delivery unit, recorded as a file in the work-packages folder of the delivery docs. | README.md:53 | - |
| acceptance record | term.delivery.acceptance_record | DELIVERY | upper.Document | A record in the work-packages folder that accepts a completed delivery item and states the implementation and verification requirements that still apply. | README.md:48 | - |

## Words with several meanings

Each entry below is one label that appears with more than one meaning in this repository. Every meaning is taken from the source file it names. Where a meaning has its own glossary id, the id is given; otherwise the words "no glossary id" show where that meaning is used.

### model

- The registry kind `model`: a base generative or auxiliary model, one of the component kinds. Glossary id: `term.component.kind`. Source: `contracts/v1/schemas/component-registry.json:23`.
- A model release: the specification object of one catalog model, which holds the provider reference, model type, input and output modalities (modalities_in and modalities_out) and context window. Glossary id: `term.model.release`. Source: `contracts/v1/schemas/catalog-item.schema.json:272`.
- The `model_type` property, with four values: generative, multimodal, reranker and embedding. Glossary id: `term.model.type`. Source: `contracts/v1/schemas/catalog-item.schema.json:281`.
- The registry kind `fine_tuned_model`, a model derived from a base model. Glossary id: `term.model.fine_tuned`. Source: `contracts/v1/schemas/component-registry.json:143`.
- The `model_name` property of an accelerator, which names a hardware model and is not an AI model. Glossary id: `term.compute.accelerator` (the accelerator object that holds it). Source: `contracts/v1/schemas/catalog-item.schema.json:486`.

### provider

- The registry kind `model_provider`: a publisher of a model or an API serving provider, not necessarily the host. Glossary id: `term.provider.model_publisher`. Source: `contracts/v1/schemas/component-registry.json:17`.
- The registry kind `hosting_platform`: an infrastructure platform offered or owned. Glossary id: `term.provider.host`. Source: `contracts/v1/schemas/component-registry.json:35`.
- The `provider_ref` property, a reference to a catalog item of kind `model_provider`, on a model specification and on an embedding model specification. No glossary id. Source: `contracts/v1/schemas/catalog-item.schema.json:276` and `contracts/v1/schemas/catalog-item.schema.json:798`.
- The placement operator value `provider`, one of the two values `self` and `provider` in the operator answer schema. Glossary id: `term.placement.operator`. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementAnswers.kt:25`.

### context

- The registry kind `context_policy`: user-selected context and output reservations. Glossary id: `term.context.policy`. Source: `contracts/v1/schemas/component-registry.json:29`.
- The `context_window_tokens` property: the largest number of tokens a model release accepts in one request, an integer with minimum 1. Glossary id: `term.context.window_tokens`. Source: `contracts/v1/schemas/catalog-item.schema.json:320`.
- The CD11-0.1 research profile, an opt-in consumer whose context budget object holds the semantics, the token ranges and the caps. No glossary id. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:6` and `core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:28`.
- The `PreviewDraftContext` class, which holds the free-text objective and context inputs of a draft. No glossary id. Source: `core/src/main/kotlin/ai/pickyour/core/preview/PreviewDraftPersistence.kt:18`.
- The `routing_context` field, an optional free-text field in the Android bug report form. No glossary id. Source: `.github/ISSUE_TEMPLATE/android-bug.yml:69`.
- The Android framework `Context` class, imported by the preview text helpers. No glossary id. Source: `preview/src/main/kotlin/ai/pickyour/android/preview/CatalogDetailText.kt:3`.

### memory

- The registry kind `memory_store`: a store that shares storage or vector infrastructure across tiers. Glossary id: `term.component.kind`. Source: `contracts/v1/schemas/component-registry.json:113`.
- Device memory, the `vram_gb` property of an accelerator. Glossary id: `term.memory.device_vram_gb`. Source: `contracts/v1/schemas/catalog-item.schema.json:490`.
- The `ram_gb` property of a compute profile, a number with minimum 0 (no description in the schema). No glossary id. Source: `contracts/v1/schemas/catalog-item.schema.json:574`.
- A physical memory pool in a placement, the `PlacementPool` class. Glossary id: `term.placement.memory_pool`. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementMemoryRecords.kt:73`.

### VRAM / vram_gb

- Device capacity: the `vram_gb` property of an accelerator, a number with minimum 0 with no unit stated in the schema. Glossary id: `term.memory.device_vram_gb`. Source: `contracts/v1/schemas/catalog-item.schema.json:490`.
- A weights-only minimum figure: the `min_weights_vram_gb` property of a model specification (no description in the schema). Glossary id: `term.memory.weights_min_vram_gb`. Source: `contracts/v1/schemas/catalog-item.schema.json:389`.
- An estimated required amount: the metric `inference.estimated_required_vram_gb` of a resource estimate. Glossary id: `term.memory.required_vram_gb`. Source: `contracts/v1/schemas/resource-estimate.schema.json:30`.
- An estimated peak per device: the metric `inference.estimated_peak_per_device_vram_gb` of a resource estimate. Glossary id: `term.memory.peak_per_device_vram_gb`. Source: `contracts/v1/schemas/resource-estimate.schema.json:31`.

### int4 / 4-bit / quantization

- The value `int4` of the weight precision enum, in the model settings. Glossary id: `term.precision.weight`. Source: `contracts/v1/schemas/selection.schema.json:158`.
- The value `int4` of the KV cache precision enum, in the context policy settings. Glossary id: `term.precision.kv_cache`. Source: `contracts/v1/schemas/selection.schema.json:209`.
- The `quantization` property of the inference engine settings, with six values: none, awq, gptq, gguf, bitsandbytes and other. Glossary id: `term.model.quantization_method`. Source: `contracts/v1/schemas/selection.schema.json:302`.

### precision

- The numeric type used to store weights, the `precision` property of the model settings, with seven values including tf32. Glossary id: `term.precision.weight`. Source: `contracts/v1/schemas/selection.schema.json:149`.
- The numeric type of the attention key and value cache, the `kv_cache_precision` property, with six values and no tf32. Glossary id: `term.precision.kv_cache`. Source: `contracts/v1/schemas/selection.schema.json:201`.
- The decimal string datatype, which allows up to 12 fraction digits and is the amount of a money value. Glossary id: `term.price.money`. Source: `contracts/v1/schemas/common.schema.json:28`.

### tool

- The registry kind `tool`: a callable capability, where mutating actions require policy review. Glossary id: `term.component.kind`. Source: `contracts/v1/schemas/component-registry.json:101`.
- The operand metric `tools.mutating_count` in a ruleset, the number of mutating tools. Glossary id: `term.agent.mutating_tool_count`. Source: `contracts/v1/schemas/ruleset.schema.json:149`.

### integration

- The registry kind `integration`: an external integration that can be called through tools. Glossary id: `term.component.kind`. Source: `contracts/v1/schemas/component-registry.json:119`.

### source / data_source / source_uri

- The registry kind `data_source`: source metadata, where raw document content is not part of the catalog. Glossary id: `term.component.kind`. Source: `contracts/v1/schemas/component-registry.json:65`.
- The `source_type` property of a data source specification, with six values such as file, url and database. No glossary id. Source: `contracts/v1/schemas/catalog-item.schema.json:707`.
- The `source_uri` property of a provenance record, which says where a fact came from. Glossary id: `term.evidence.provenance`. Source: `contracts/v1/schemas/common.schema.json:73`.
- The `source_input` field of a placement runtime binding. No glossary id. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementAnswers.kt:24`.
- The `source_quantity` field of a placement quantity trace. No glossary id. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementAnswers.kt:29`.

### evidence

- A provenance record: the object with a source URI, a checked date, a verification status and notes. Glossary id: `term.evidence.provenance`. Source: `contracts/v1/schemas/common.schema.json:69`.
- A resource estimate document, titled "Version-pinned external compute and model-capacity estimates". No glossary id for the document; its entries are `term.estimate.resource` (`contracts/v1/schemas/resource-estimate.schema.json:23`). Source: `contracts/v1/schemas/resource-estimate.schema.json:109`.
- A CD1 answer record, the class `Cd1Answer` of the opt-in CD1 profile. No glossary id. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/answers/Cd1Answers.kt:32`.
- The display label of an evidence claim, an enum with five values such as `USER_SUPPLIED` and `ESTIMATED`. No glossary id. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/EvidencePresentationPolicy.kt:44`.
- An evidence correction report, the public GitHub issue form for a claim, source, price or presentation. Glossary id: `term.support.evidence_correction`. Source: `.github/ISSUE_TEMPLATE/android-evidence-correction.yml:1`.
- An accepted receiving record: the term the repository README uses for the record that accepts a delivery item. Glossary id: `term.delivery.acceptance_record`. Source: `README.md:48`.

### verified / confidence / estimated

- The verification grade of a provenance record, with four values: verified, user_supplied, estimated and unverified. Glossary id: `term.evidence.verification_status`. Source: `contracts/v1/schemas/common.schema.json:82`.
- The confidence of a resource estimate, with four values: verified, calibrated, estimated and unverified. Glossary id: `term.estimate.verification`. Source: `contracts/v1/schemas/resource-estimate.schema.json:59`.
- The confidence of a cost line, with three values: high, medium and low. Glossary id: `term.cost.confidence`. Source: `contracts/v1/schemas/cost-estimate.schema.json:84`.

### unknown

- The CD1 answer state `UNKNOWN` is a client enum value of the opt-in CD1 profile, with the encoded value `unknown`; its glossary id is `term.status.cd1_answer_state` (the id of the CD1 row). No glossary id for the wire value; its enums are `term.rule.outcome`, `term.cost.coverage` and `term.price.billing_class`. Sources: `core/src/main/kotlin/ai/pickyour/core/evidence/answers/Cd1Answers.kt:14`, `contracts/v1/schemas/evaluation-report.schema.json:62`, `contracts/v1/schemas/cost-estimate.schema.json:122` and `contracts/v1/schemas/catalog-item.schema.json:77`.
- The rule outcome value `unknown` of an evaluation finding. Glossary id: `term.rule.outcome`. Source: `contracts/v1/schemas/evaluation-report.schema.json:62`.
- The cost coverage value `unknown`, one of three values of the cost coverage enum. Glossary id: `term.cost.coverage`. Source: `contracts/v1/schemas/cost-estimate.schema.json:122`.
- The billing class value `unknown`, one of four billing classes. Glossary id: `term.price.billing_class`. Source: `contracts/v1/schemas/catalog-item.schema.json:77`.
- The candidate verdict `UNKNOWN`, one of three verdicts for one candidate in one slot. Glossary id: `term.compatibility.candidate_verdict`. Source: `core/src/main/kotlin/ai/pickyour/core/evaluation/CompatibleOptions.kt:19`.
- The context outcome `UNKNOWN` of a context check (enum ContextOutcome, with the same four values as the placement outcome). Glossary id: `term.placement.outcome` (the placement enum with the same four values; ContextOutcome is a separate enum). Source: `core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:8`; the placement enum is at `core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementResults.kt:5`.
- The budget semantics value `UNKNOWN`, one of shared, separate and unknown. Glossary id: `term.context.budget_semantics`. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/placement/context/ContextValues.kt:12`.
- The guest scope notice that compatibility, capacity, quality and price are not known for a draft that has not been analysed or quoted. It is a notice, not the verdict `UNKNOWN`. No glossary id. Source: `docs/BUILDER_STATUS_LANGUAGE.md:23`.
- A catalog reference whose literal id is `unknown` is a supplied identifier and not a placeholder value. No glossary id. Source: `docs/BUILDER_STATUS_LANGUAGE.md:50`.

### price / cost

- A rate line of a pricebook, with the unit price, the meter and the price type. Glossary id: `term.price.rate`. Source: `contracts/v1/schemas/pricebook.schema.json:55`.
- The total of a cost estimate, a money value. Glossary id: `term.cost.estimate`. Source: `contracts/v1/schemas/cost-estimate.schema.json:117`.
- The `price_type` value `estimate`, one of list, contract and estimate. Glossary id: `term.price.price_type`. Source: `contracts/v1/schemas/pricebook.schema.json:73`.
- The `method` property of a cost line, which says how the cost was derived. Glossary id: `term.cost.method`. Source: `contracts/v1/schemas/cost-estimate.schema.json:73`.
- The monthly budget of a cost policy, the `monthly_budget_amount` property. No glossary id. Source: `contracts/v1/schemas/selection.schema.json:738`.

### estimate / estimator

- A resource estimate document, titled "Version-pinned external compute and model-capacity estimates". No glossary id for the document; its entries are `term.estimate.resource` (`contracts/v1/schemas/resource-estimate.schema.json:23`). Source: `contracts/v1/schemas/resource-estimate.schema.json:109`.
- A cost estimate: the document titled "Auditable cost estimate based on pinned build and pricebook". Glossary id: `term.cost.estimate`. Source: `contracts/v1/schemas/cost-estimate.schema.json:161`.
- The `price_type` value `estimate` on a pricebook rate. Glossary id: `term.price.price_type`. Source: `contracts/v1/schemas/pricebook.schema.json:78`.
- The `estimator_id` property of a resource estimate entry, which names the estimator. No glossary id. Source: `contracts/v1/schemas/resource-estimate.schema.json:49`.

### benchmark / quality / evaluation

- An evaluation report, titled "Deterministic compatibility evaluation for a pinned build revision". Glossary id: `term.report.compatibility`. Source: `contracts/v1/schemas/evaluation-report.schema.json:175`.
- A quality evaluation run, titled "Measured quality/safety evaluation evidence, separate from compatibility". Glossary id: `term.eval.quality_run`. Source: `contracts/v1/schemas/quality-evaluation-run.schema.json:121`.
- The registry kind `evaluation_suite`: a suite that defines evaluation gates, not measured results. Glossary id: `term.component.kind`. Source: `contracts/v1/schemas/component-registry.json:155`.
- The evaluation package's adapter, which receives a build, a ruleset and a report and accepts or rejects them, for example on a binding mismatch. No glossary id. Source: `core/src/main/kotlin/ai/pickyour/core/evaluation/ReferenceReportAdapter.kt:39`.

### status / state / lifecycle

- The catalog item `status` property, with four values: active, preview, deprecated and retired. Glossary id: `term.catalog.lifecycle`. Source: `contracts/v1/schemas/catalog-item.schema.json:66`.
- The build `lifecycle` property, with five values: draft, validated, ready, deployed and archived. Glossary id: `term.build.lifecycle`. Source: `contracts/v1/schemas/build.schema.json:24`.
- The deployment manifest `status` property, with five values: proposed, approved, rejected, deployed and rolled_back. Glossary id: `term.deploy.manifest_status`. Source: `contracts/v1/schemas/deployment-manifest.schema.json:88`.
- The storage state of a planning draft form, the enum `PlanningDraftState` with five values. Glossary id: `term.draft.storage_state`. Source: `preview/src/main/kotlin/ai/pickyour/android/preview/T6PlanningSection.kt:12`.
- The CD1 answer state, the enum `Cd1State` with five values. Glossary id: `term.status.cd1_answer_state`. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/answers/Cd1Answers.kt:13`.
- The quality run `status` property, with three values: passed, failed and incomplete. Glossary id: `term.eval.quality_run`. Source: `contracts/v1/schemas/quality-evaluation-run.schema.json:27`.

### component

- A component kind in the registry, one of 29 kind keys such as `workload` and `model`. Glossary id: `term.component.kind`. Source: `contracts/v1/schemas/component-registry.json:4`.
- A Kotlin UI class named `ComponentFormCheckpoint`, in the preview package. No glossary id. Source: `preview/src/main/kotlin/ai/pickyour/android/preview/ComponentFormCheckpoint.kt:8`.
- The title of a UI document, "Component selection text presentation". No glossary id. Source: `docs/COMPONENT_SELECTION_PRESENTATION.md:1`.

### mode

- The deployment mode `mode` property, with four values: api, managed, self_hosted and hybrid. Glossary id: `term.deployment.mode`. Source: `contracts/v1/schemas/catalog-item.schema.json:220`.
- The `serving_mode` setting of a model selection, with two values: api and weights. Glossary id: `term.model.access_mode`. Source: `contracts/v1/schemas/selection.schema.json:161`.
- The `access_modes` list of a model specification, with the same two values api and weights. Glossary id: `term.model.access_mode`. Source: `contracts/v1/schemas/catalog-item.schema.json:337`.
- The placement mode enum `PlacementMode`, with five values: SELF_HOSTED, MANAGED, API, HYBRID and UNKNOWN. Its four shared values are the catalog deployment modes (`term.deployment.mode`); the enum adds UNKNOWN. No glossary id of its own. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementDeployment.kt:3`.
- The `rollout_strategy` property of a deployment manifest, with four values: canary, blue_green, rolling and manual. Glossary id: `term.deploy.rollout_strategy`. Source: `contracts/v1/schemas/deployment-manifest.schema.json:72`.

### draft

- A local draft: one local draft for each existing, durably provisioned app-private directory. Glossary id: `term.build.local_draft`. Source: `core/src/main/kotlin/ai/pickyour/core/drafts/LocalDraftStore.kt:89`.
- The speculative draft role of a placement, the enum value `DRAFT_TARGET` encoded as `speculative_draft`. Glossary id: `term.placement.role`. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/placement/PlacementBindings.kt:9`.
- The build lifecycle value `draft`. Glossary id: `term.build.lifecycle`. Source: `contracts/v1/schemas/build.schema.json:27`.

### snapshot

- A catalog snapshot, titled "Versioned catalog snapshot". Glossary id: `term.catalog.snapshot`. Source: `contracts/v1/schemas/catalog-snapshot.schema.json:35`.
- A local snapshot archive, which keeps up to 32 retained snapshots (default maxSnapshots 32, `core/src/main/kotlin/ai/pickyour/core/drafts/LocalSnapshotArchive.kt:19`). Glossary id: `term.build.snapshot` for one retained snapshot in the archive. Source: `core/src/main/kotlin/ai/pickyour/core/drafts/LocalSnapshotArchive.kt:35`.
- A build snapshot, titled "AI Builder versioned build snapshot". Glossary id: `term.build.build`. Source: `contracts/v1/schemas/build.schema.json:222`.

### region

- The region of a hosting platform setting. No glossary id. Source: `contracts/v1/schemas/selection.schema.json:222`.
- The region of a model provider setting, and the `supported_regions` list of a model provider specification. No glossary id. Source: `contracts/v1/schemas/selection.schema.json:116` and `contracts/v1/schemas/catalog-item.schema.json:251`.
- The region of a compute profile specification. No glossary id. Source: `contracts/v1/schemas/catalog-item.schema.json:582`.
- The region of a pricebook rate line. No glossary id. Source: `contracts/v1/schemas/pricebook.schema.json:52`.
- The objective input `REGION`, one of three required objective inputs. Glossary id: `term.objective.required_input`. Source: `core/src/main/kotlin/ai/pickyour/core/preview/PreviewObjectiveGuidance.kt:7`.
- The `allowed_regions` list of a deployment mode specification. No glossary id. Source: `contracts/v1/schemas/catalog-item.schema.json:229`.

### T0–T6

- The component tier, an enum with seven values from T0 to T6. Glossary id: `term.component.tier`. Source: `contracts/v1/schemas/catalog-item.schema.json:45`.
- The T6 guidance: the Kotlin object `PreviewT6Guidance`, which gives recorded counts of the T6 kinds as planning guidance. No glossary id. Source: `core/src/main/kotlin/ai/pickyour/core/preview/PreviewT6Guidance.kt:15`.

### profile

- A compute profile, the specification of a provisionable host or instance. Glossary id: `term.compute.sku`. Source: `contracts/v1/schemas/catalog-item.schema.json:552`.
- The CD1 answer profile constant `CD1_ANSWER_PROFILE` with the value `cd1-0.2`. No glossary id. Source: `core/src/main/kotlin/ai/pickyour/core/evidence/answers/Cd1Answers.kt:11`.
- The diagnostic profile name `local-slot-empty-frozen-diagnostics/1` used for candidate comparison. No glossary id. Source: `docs/BUILDER_STATUS_LANGUAGE.md:31`.

### agent

- The registry kind `agent_framework`: framework orchestration capabilities, at tier T4. Glossary id: `term.component.kind`. Source: `contracts/v1/schemas/component-registry.json:95`.
- The billing meter `agent_run`, one of the thirteen billing meters. Glossary id: `term.price.meter`. Source: `contracts/v1/schemas/pricebook.schema.json:46`.

### KB / knowledge_base

- The registry kind `knowledge_base`: a logical curated corpus whose sources may span connectors. Glossary id: `term.component.kind`. Source: `contracts/v1/schemas/component-registry.json:71`.

## Differences that are easy to trip over

- `max_latency_ms` and `latency_budget_ms` are two different fields. `max_latency_ms` is a build objective, defined in the objectives object of the build schema (`contracts/v1/schemas/build.schema.json:79`). `latency_budget_ms` is a workload setting, defined in the settings of a selection (`contracts/v1/schemas/selection.schema.json:99`) and in the workload specification of a catalog item (`contracts/v1/schemas/catalog-item.schema.json:192`).
- `vram_gb` and `min_weights_vram_gb` are two different fields. `vram_gb` is defined in the accelerator specification (`contracts/v1/schemas/catalog-item.schema.json:490`). `min_weights_vram_gb` is defined in the model specification (`contracts/v1/schemas/catalog-item.schema.json:389`).
- `modalities`, `modalities_in` and `supported_modalities` are three different fields. `modalities` is defined in the workload specification (`contracts/v1/schemas/catalog-item.schema.json:161`) and the data source specification (`contracts/v1/schemas/catalog-item.schema.json:718`). `modalities_in` is defined in the model specification (`contracts/v1/schemas/catalog-item.schema.json:290`). `supported_modalities` is defined in the knowledge base specification (`contracts/v1/schemas/catalog-item.schema.json:769`) and the embedding model specification (`contracts/v1/schemas/catalog-item.schema.json:824`). The data source specification has `modalities` (`contracts/v1/schemas/catalog-item.schema.json:718`) and no `supported_modalities` field.
