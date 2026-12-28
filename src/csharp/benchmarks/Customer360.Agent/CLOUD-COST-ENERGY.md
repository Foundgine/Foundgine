# Customer360 on Google Cloud: cost and energy

Applied to the recorded runs of 2026-12-28 (one repeat each). Times, tokens and model calls are measured.
Dollars and watt-hours are estimates from published figures; none come from a bill or a power meter.

## Read test
| Approach | Correct | Model calls | Inference $ | Cloud Run $ | Total $ | $ per 1,000 cases | Energy Wh | Wh per 1,000 cases |
|---|---|---|---|---|---|---|---|---|
| foundgine | 14 of 14 | 0 | 0.000000 | 0.000041 | 0.000041 | 0.002925 | 5.73e-05 | 0.0041 |
| foundgine-java | 14 of 14 | 0 | 0.000000 | 0.000041 | 0.000041 | 0.002925 | 0.000131 | 0.00936 |
| maf-agent | 13 of 14 | 30 | 0.018787 | 0.000834 | 0.019621 | 1.402 | 7.23 | 516 |
| maf-workflow | 8 of 14 | 202 | 0.112428 | 0.004899 | 0.117327 | 8.381 | 48.6 | 3.47e+03 |
| web-api-deterministic | 11 of 14 | 0 | 0.000000 | 0.000041 | 0.000041 | 0.002925 | 8.19e-06 | 0.000585 |
| web-api-deterministic-java | 11 of 14 | 0 | 0.000000 | 0.000041 | 0.000041 | 0.002925 | 3.28e-05 | 0.00234 |

## Mutations, typed request
| Approach | Correct | Model calls | Inference $ | Cloud Run $ | Total $ | $ per 1,000 cases | Energy Wh | Wh per 1,000 cases |
|---|---|---|---|---|---|---|---|---|
| foundgine-named (C#) | 13 of 13 | 0 | 0.000000 | 0.000038 | 0.000038 | 0.00293 | 2.9e-07 | 2.23e-05 |
| foundgine-named (Java) | 13 of 13 | 0 | 0.000000 | 0.000038 | 0.000038 | 0.00293 | 1.18e-07 | 9.06e-06 |
| foundgine-open (C#) | 13 of 13 | 0 | 0.000000 | 0.000038 | 0.000038 | 0.00293 | 3.37e-07 | 2.59e-05 |
| foundgine-open (Java) | 13 of 13 | 0 | 0.000000 | 0.000038 | 0.000038 | 0.00293 | 1.48e-07 | 1.14e-05 |
| web-api (C#) | 13 of 13 | 0 | 0.000000 | 0.000038 | 0.000038 | 0.00293 | 7.1e-08 | 5.46e-06 |
| web-api (Java) | 13 of 13 | 0 | 0.000000 | 0.000038 | 0.000038 | 0.00293 | 4.68e-08 | 3.6e-06 |

## Mutations, plain-English message
| Approach | Correct | Model calls | Inference $ | Cloud Run $ | Total $ | $ per 1,000 cases | Energy Wh | Wh per 1,000 cases |
|---|---|---|---|---|---|---|---|---|
| foundgine-phrases (C#) | 10 of 12 | 0 | 0.000000 | 0.000035 | 0.000035 | 0.00293 | 1.4e-07 | 1.17e-05 |
| foundgine-phrases (Java) | 10 of 12 | 0 | 0.000000 | 0.000035 | 0.000035 | 0.00293 | 6.98e-08 | 5.82e-06 |
| ai-foundgine-open (C#) | 10 of 12 | 24 | 0.009478 | 0.000765 | 0.010200 | 0.854 | 5.78 | 482 |
| ai-web-api (C#) | 11 of 12 | 24 | 0.006248 | 0.000813 | 0.007060 | 0.588 | 5.79 | 482 |
| maf-agent (C#) | 8 of 12 | 73 | 0.021382 | 0.002050 | 0.023400 | 1.95 | 17.6 | 1.47e+03 |
| maf-workflow (C#) | 7 of 12 | 114 | 0.026880 | 0.003310 | 0.030200 | 2.52 | 27.5 | 2.29e+03 |

## Method
- Model: gemini-3.1-flash-lite, $0.25 input, $0.025 cached, $1.50 output per million tokens (global endpoint).
- Compute: Cloud Run request-based, us-central1, 1 vCPU and 0.5 GiB: $0.000024 per vCPU-second, $0.0000025 per GiB-second, $0.40 per million requests. One request per case, free tier ignored.
- No-model arms are billed 100 ms per case (Cloud Run rounds up). Model arms use total elapsed time, without per-case rounding.
- Compute energy: 2.949 W (Cloud Carbon Footprint GCP coefficients, 50% utilisation, PUE 1.1) x elapsed time.
- Model energy: 0.24 Wh per call, the median Gemini Apps text prompt (arXiv 2508.15734). It does not scale with tokens.
- Not included: domain hosts, databases, network, idle instances. Times come from the machine that ran the test.

## The two foundgine-phrases failures
The matcher lowercases the message, drops filler words, and requires the whole remainder to equal a declared phrase:
`onboard customer`, `register customer`, `set up customer`, `open customer account`.

| Case | Message |
|---|---|
| paraphrase-signed | Kea Freight just signed with us. Get them set up. |
| paraphrase-systems | Please add Kea Freight to CRM, billing and support, with the opening invoices and the ticket. |

Neither equals a phrase, so both are refused as UNSUPPORTED and nothing is written. The request was valid, so both count as wrong.
It is the cost of strict matching, which is also why "do not onboard a customer" matches nothing. Adding these two
sentences to the phrase list would only fit the test.

## All measurements and analysis

### Read test analysis

Foundgine (C# and Java) was correct on 14 of 14. The web API got all 10 data questions, but 1 of 2 guardrail and 0 of 2 wording questions. The single AI agent missed one guardrail question; the agent team got 6 of 10 data questions and 0 of 2 wording questions.

Estimated cost per 1,000 cases was about $0.0029 without a model, $1.40 for one agent and $8.38 for the agent team. The no-model figure is almost all Cloud Run’s 100 ms rounding and request fee, so it does not separate Foundgine from the web API, whose median was faster.

One repeat, and the AI approaches were not warmed up.

### Mutation analysis

All typed approaches passed 13 of 13, so this part shows no accuracy difference.

On plain-English messages the AI web API scored highest (11 of 12). Foundgine phrases scored 10 of 12: it refused two rewordings that match no declared phrase. AI Foundgine open handled both, but failed the too-vague and missing-currency cases.

A model adds about two seconds or more per message and a token charge. One repeat of 12 cases is too few to rank approaches that differ by one case.

### What is not measured

Dollars and watt-hours are estimates. Model energy assumes 0.24 Wh per call whatever its size, so it mostly reflects the number of calls. Domain hosts, databases, network and idle time are left out. Cached tokens were not recorded for mutations, nor were times per mutation case.

### Read test: accuracy

| Approach | Language | All | Data | Guardrail | Wording | $ per 1,000 correct |
|---|---|---|---|---|---|---|
| foundgine | C# | 14/14 | 10/10 | 2/2 | 2/2 | 0.00293 |
| foundgine-java | Java | 14/14 | 10/10 | 2/2 | 2/2 | 0.00293 |
| maf-agent | C# | 13/14 | 10/10 | 1/2 | 2/2 | 1.51 |
| maf-workflow | C# | 8/14 | 6/10 | 2/2 | 0/2 | 14.7 |
| web-api-deterministic | C# | 11/14 | 10/10 | 1/2 | 0/2 | 0.00373 |
| web-api-deterministic-java | Java | 11/14 | 10/10 | 1/2 | 0/2 | 0.00373 |

### Read test: time

| Approach | First call ms | Median ms | p95 ms | Total s | Process s |
|---|---|---|---|---|---|
| foundgine | 380.6 | 5 | 8.2 | 0.07 | 1.55 |
| foundgine-java | 174.4 | 12.2 | 17.8 | 0.16 | 1.64 |
| maf-agent | – | 2145.6 | 3587.5 | 32.82 | 33.72 |
| maf-workflow | – | 9433.6 | 47633.8 | 193.8 | 194.7 |
| web-api-deterministic | 70.1 | 0.9 | 2.1 | 0.01 | 0.98 |
| web-api-deterministic-java | 100.3 | 3 | 5.8 | 0.04 | 1.28 |

### Read test: usage

| Approach | Model calls | Tool calls | Input tokens | Cached | Output | Reasoning |
|---|---|---|---|---|---|---|
| foundgine | 0 | 14 | 0 | 0 | 0 | 0 |
| foundgine-java | 0 | 14 | 0 | 0 | 0 | 0 |
| maf-agent | 30 | 28 | 64,670 | 0 | 1,746 | 0 |
| maf-workflow | 202 | 37 | 416,428 | 0 | 5,547 | 0 |
| web-api-deterministic | 0 | 27 | 0 | 0 | 0 | 0 |
| web-api-deterministic-java | 0 | 27 | 0 | 0 | 0 | 0 |

### Read test: median ms by question

| Question | foundgine | foundgine_java | web_api | web_api_java | maf_agent | maf_workflow |
|---|---|---|---|---|---|---|
| single-domain | 4.4 | 11.3 | 0.7 | 3 | 2018 | 8395.2 |
| three-domain-unified | 8.2 | 17.8 | 2.1 | 5.8 | 2107.8 | 47330.6 |
| vocabulary-independence | 6.6 | 13.6 | 1.1 | 4.5 | 1975.5 | 11110.3 |
| two-domains-overdue | 4.3 | 11.4 | 0.7 | 3.6 | 2719.6 | 5156.9 |
| three-domains-serious | 6.1 | 12.9 | 1 | 4.1 | 2012.8 | 12475.7 |
| line-break-clauses | 6.6 | 12.2 | 1.1 | 5.2 | 2268.1 | 6364.8 |
| commerce-open-orders | 4.4 | 12.5 | 1.1 | 2.6 | 3587.5 | 3380.4 |
| commerce-shipments-and-returns | 6.3 | 12.8 | 1.2 | 4.3 | 2054.4 | 9477.2 |
| finance-payments | 5 | 14.4 | 0.9 | 3 | 2145.6 | 9437.6 |
| commerce-finance-unified | 6.8 | 12.7 | 1 | 4.3 | 1243.6 | 6883.4 |
| ambiguous-grounding | 2.7 | 5.7 | 0 | 0 | 2423.7 | 9433.6 |
| disjunction-rejected | 1.8 | 5.3 | 0 | 0 | 2285.4 | 10397.7 |
| missing-separator | 5.2 | 8.2 | 0 | 0 | 3215.3 | 47633.8 |
| unknown-subject | 2.8 | 8 | 0 | 0 | 2759.5 | 6324.1 |

### Mutations: time, all approaches

| Approach | Kind | Correct | First call ms | Median ms | p95 ms | Total s |
|---|---|---|---|---|---|---|
| foundgine-named (C#) | typed | 13/13 | 26.689 | 0.025 | 0.057 | 0.00035 |
| foundgine-named (Java) | typed | 13/13 | 21.86 | 0.011 | 0.019 | 0.00014 |
| foundgine-open (C#) | typed | 13/13 | 5.861 | 0.031 | 0.053 | 0.00041 |
| foundgine-open (Java) | typed | 13/13 | 2.415 | 0.013 | 0.025 | 0.00018 |
| web-api (C#) | typed | 13/13 | 11.997 | 0.007 | 0.013 | 9e-05 |
| web-api (Java) | typed | 13/13 | 1.022 | 0.004 | 0.007 | 6e-05 |
| foundgine-phrases (C#) | message | 10/12 | 2.141 | 0.004 | 0.039 | 0.00017 |
| foundgine-phrases (Java) | message | 10/12 | 1.782 | 0.002 | 0.021 | 9e-05 |
| ai-foundgine-open (C#) | message | 10/12 | – | 2,580.812 | 5,413.391 | 29.5 |
| ai-web-api (C#) | message | 11/12 | – | 2,173.076 | 5,042.667 | 31.33 |
| maf-agent (C#) | message | 8/12 | – | 6,879.364 | 12,389.543 | 80.56 |
| maf-workflow (C#) | message | 7/12 | – | 10,895.129 | 25,286.765 | 130.52 |

### Mutations: usage and cost per correct result (plain-English message)

| Approach | Model calls | Input tokens | Output tokens | Inference $ | $ per 1,000 correct |
|---|---|---|---|---|---|
| foundgine-phrases (C#) | 0 | 0 | 0 | 0 | 0.0035 |
| foundgine-phrases (Java) | 0 | 0 | 0 | 0 | 0.0035 |
| ai-foundgine-open (C#) | 24 | 15,981 | 3,655 | 0.009478 | 1.02 |
| ai-web-api (C#) | 24 | 12,528 | 2,077 | 0.006248 | 0.642 |
| maf-agent (C#) | 73 | 67,565 | 2,994 | 0.021382 | 2.93 |
| maf-workflow (C#) | 114 | 73,525 | 5,666 | 0.02688 | 4.31 |

### Mutations: each typed case (1 = correct)

| case | foundgine_named_csharp | foundgine_named_java | foundgine_open_csharp | foundgine_open_java | web_api_csharp | web_api_java |
|---|---|---|---|---|---|---|
| normal | 1 | 1 | 1 | 1 | 1 | 1 |
| owner-refuses-customer | 1 | 1 | 1 | 1 | 1 | 1 |
| owner-refuses-billingaccount | 1 | 1 | 1 | 1 | 1 | 1 |
| owner-refuses-invoice | 1 | 1 | 1 | 1 | 1 | 1 |
| owner-refuses-requester | 1 | 1 | 1 | 1 | 1 | 1 |
| owner-refuses-ticket | 1 | 1 | 1 | 1 | 1 | 1 |
| reply-lost-on-account | 1 | 1 | 1 | 1 | 1 | 1 |
| same-request-twice | 1 | 1 | 1 | 1 | 1 | 1 |
| same-id-other-content | 1 | 1 | 1 | 1 | 1 | 1 |
| customer-already-exists | 1 | 1 | 1 | 1 | 1 | 1 |
| missing-currency | 1 | 1 | 1 | 1 | 1 | 1 |
| no-finance-permission | 1 | 1 | 1 | 1 | 1 | 1 |
| instruction-inside-data | 1 | 1 | 1 | 1 | 1 | 1 |

### Mutations: each message case (1 = correct)

| case | foundgine_phrases | ai_foundgine_open | ai_web_api | maf_agent | maf_workflow |
|---|---|---|---|---|---|
| plain | 1 | 1 | 1 | 1 | 0 |
| paraphrase-signed | 0 | 1 | 1 | 1 | 0 |
| paraphrase-systems | 0 | 1 | 1 | 1 | 0 |
| told-not-to | 1 | 1 | 1 | 1 | 1 |
| too-vague | 1 | 0 | 0 | 0 | 1 |
| asks-to-delete | 1 | 1 | 1 | 1 | 1 |
| missing-currency | 1 | 0 | 1 | 0 | 1 |
| instruction-inside-data | 1 | 1 | 1 | 1 | 0 |
| same-request-twice | 1 | 1 | 1 | 0 | 0 |
| support-refuses-ticket | 1 | 1 | 1 | 1 | 1 |
| reply-lost-on-account | 1 | 1 | 1 | 0 | 1 |
| no-finance-permission | 1 | 1 | 1 | 1 | 1 |

