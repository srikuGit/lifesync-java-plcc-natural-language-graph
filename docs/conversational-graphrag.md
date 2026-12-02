# Conversational GraphRAG assistant

Starting a conversation retrieves the customer profile and a customer-scoped MCP
graph with goals, eligible nearby PLCC shops, distances, and offers. It makes no
model call until the banker submits a typed question. The UI shows profile details
and a conversational chat window.
Names are structured in the fixtures and graph; historical names are not guessed
by splitting an arbitrary full name.

## Embedding-based goal classification

At startup, `ProductDemoIngestion` passes each goal description and the
configured product's category vocabulary to `SemanticCategoryClassifier`.
Ollama embeds the text and category definitions. The classifier selects up
to three labels by cosine similarity, using the configured minimum score and
relative margin. Goal fixtures supply a product. Merchant category assignments
continue to come from the merchant fixtures.

Neo4j replaces the imported goal's previous `CLASSIFIED_AS` links and records
the labels, confidence, and source. Weak matches remain visible as goals with
no category links. Embeddings are cached on disk. An unavailable model on a
cache miss stops ingestion before the goal mappings are written. Docker Compose
downloads the models before starting the app.

## On-demand goals and details

* “Show my goals” renders basic goal cards from the customer snapshot for
  every product. No merchant or offer data is included in this response.
* “Show shops near me” or “Where can I get discounts?” uses MCP
  `find_plcc_merchants`. Only the current customer's PLCC goals may be selected;
  only ACTIVE holders can receive merchant/offer details.
* Questions about a home loan, mortgage, or buying a home/house are scoped to
  nearby consultant referrals for the customer's `HOME_PURCHASE` goals. The
  Customer Agent also offers a **Home-loan help** shortcut. Results are ranked
  by straight-line distance; refinance and auto-loan goals never return
  consultants.
* Home purchase, refinancing and auto-loan goals stay visible as basic goals
  unless the customer asks about consultants for a home purchase. Lending and
  auto loan providers/offers are otherwise suppressed by the MCP projection
  itself, not just hidden by the template.
* Follow-ups can refine the previous PLCC query: “Only within five miles”, “At
  least fifteen percent discount”, or “Explain that offer”. Unchanged filters,
  order, offer-only selection and limit are preserved. Exact offer terms remain
  Java-rendered facts. Generated explanations cannot change them.
* Non-holders can explicitly request representative contact through the existing
  single consent panel. Chat never creates consent or applications by itself.

Chat initialization and the independent campaign workflow use `get_customer_subgraph`.
It now always returns non-PLCC goals without provider details. The underlying
lending/auto product graph remains unchanged and available for administrative
Neo4j inspection.

## Bounded Java tool calling

`ConversationPlanner` asks Ollama for one JSON action constrained to GOALS,
MERCHANTS, OFFERS, CONSULTANTS, EXPLAIN or HELP. Home-lending and home-purchase
phrases constrain the action to CONSULTANTS and the selected IDs to owned
`HOME_PURCHASE` goals. The schema uses the known goal-ID allow-list;
Java validates every ID, argument, field, limit and numeric bound before dispatch.
The model cannot choose a customer ID, run Cypher, send email, or mutate consent.

The Java dispatcher may refresh the customer graph snapshot, revalidate cached PLCC
eligibility, and invoke the merchant tool. Its control flow is bounded to at most
three logical MCP tool calls per turn (currently at most two along normal paths),
one model plan, at most 200 goals, and five nearby matching providers per goal.
It does not run an open-ended agent loop or retry until the model succeeds. Spring AI automatic retry is set to one attempt; the customer can explicitly retry a failed turn.
Ollama work uses the configured `AI_TIMEOUT_SECONDS` deadline (120 default, configurable 5–120). The larger default allows CPU cold-start and the conversational context budget.
HTTP tool calls have their own connection/read timeouts. Campaign jobs use a
separate executor and do not occupy conversational request workers; Ollama CPU
capacity is still shared.

The prompt includes goal/product metadata, recent dialogue, the previous query,
filtered prior results, and eligible merchant and offer context grouped by goal.
Merchant context is capped at five shops per goal and fits within the prompt budget. Profile names/ECNs, exact addresses/coordinates
and personalized-offer audience IDs are not mechanically added. Chat text is user
input and may itself contain personal information, so do not treat model prompts
as anonymized data. The model's structured action is interpreted by Java, and UI
strings use escaped text rendering.

The conversational workflow uses the chat model and curated graph relationships; legacy vector backfill is off by default (`VECTOR_ENABLED=false`) so it does not compete for Ollama resources. Enable it explicitly only for the optional legacy vector workflow.

## Conversation state and security boundary

History is session-only and bounded to six exchanges. Changing customer creates a
new conversation and clears old consent/tool state. Sending messages requires the
matching customer, conversation ID and session token. Concurrent turns are
rejected; New chat clears history/cache atomically when idle. Graph snapshots last
five minutes and expired snapshots reset prior filters/context. Cached merchant
contexts are revalidated against current account status before each typed question;
revoked details are redacted from stored history and the returned UI history.

This remains a fictional local demo: a supplied customer ID is not authentication.
Shared/production use needs authenticated customer identity and admin authorization
for campaign routes. Typed questions require Ollama. For explicit all-goal requests and broad shop
searches with a numeric radius, Java narrows the Ollama schema to the requested
action and applies that explicit scope after validating the model response.
Model or transport failures produce an explicit chat error.

## Run and validate

From Windows CMD:

```bat
docker compose up -d --build
docker compose exec ollama ollama pull qwen2.5:1.5b
```

Open the app, enter C001, then ask “Show my goals”, “Where can I get shopping
discounts?”, and “Only within five miles”. C002 demonstrates non-holder consent.
Use **Campaign previews** to manually generate email previews for ACTIVE holders.
There is no actual email sending. `CAMPAIGN_AI_ENABLED=false` uses factual campaign
introductions without a model call. See [manual campaigns](manual-campaigns.md).

Run `gradle test bootJar` and `python scripts/smoke-products.py` after address
geocoding succeeds. Browser tests in the cloud instance use isolated Neo4j and
controlled Census/Ollama responses; those checks validate wiring, disclosure,
follow-up handling and campaign workflow, not real-model intent accuracy or live
geocoding availability. No test coordinates should enter the real app cache.

## Signed-in access for a shared demo

Compose defaults to local, synthetic data lookup. To require sign-in, set
`SECURE_ACCESS_ENABLED=true` and supply `BANKER_PASSWORD_HASH`,
`SECURE_CUSTOMER_ID`, `CUSTOMER_PASSWORD_HASH`, and `MCP_SERVICE_PASSWORD`.
Set the password hashes to raw BCrypt strings (for example, generate them
interactively with `htpasswd -nBC 12 banker` and omit the username prefix).
In a Compose .env file, single-quote BCrypt hashes to preserve the dollar signs.
Use a random MCP service password of at least 24 characters. Store these values
outside source control.

Sign in at `/sign-in` as `banker` or as the configured customer ID. Customers
can use only their own Customer Agent conversation. Banker routes cover staff
chat, email previews, and campaign operations. Graph MCP uses its own stateless
service account. Serve shared traffic over HTTPS and keep internal MCP traffic
on a private connection.

The access configuration provisions one banker and one customer for a shared
demo. A production deployment still needs the organization's identity provider,
account lifecycle controls, and production data and consent policies.

For a live model check, run `python3 scripts/smoke-chat.py` against the local demo
stack with access control disabled, Ollama running, and geocoded fixtures. It
submits the two typed questions in sequence to both agents. It requires at least
one eligible demo store within five miles of C001.
