# Your AI assistant can ask anything. What is it allowed to do?

Most business software answers only the questions someone planned for. Every new question waits for a new screen or a new API call. AI assistants make that harder, because they ask in ways nobody predicted, and some of what they ask for is a change.

Foundgine is an open source project for .NET and Java that starts from a different place. You describe your business once: what the things are, what people call them, how they connect, who may see or change what, and which rules always hold. Apps and assistants then send requests in those terms, and each one is checked before it touches your data.

## One order, ten steps

Our example is a small supply chain with customers, orders, products, stock and shipments. Here is one order's life.

1. A sales person asks for "clients". The business has said that means customers, so that is what comes back, for their company only.
2. A viewer asks for customer names and email addresses, and gets the names only.
3. The viewer tries to place an order. Refused.
4. Sales places it.
5. Sales tries to set the price. Refused: a request cannot set a price.
6. Sales adds two crates.
7. Someone from another company tries to cancel the order. Nothing changes.
8. Sales cancels it while it is still pending.
9. Sales tries to add one more line. Refused: lines change only while the order is pending.
10. The order is read back: cancelled, with the customer's name.

Every step is an automated test. If someone changes a rule or a permission and the story no longer holds, the build can catch it.

## What you write, and what you don't

You write YAML: the business definition, the rules, and the tests with their data. A rule reads like this:

```yaml
- {entity: OrderLine, when: [create, update], forbid: [UnitPrice],
   code: price_is_not_input, message: A request cannot set a price.}
```

A code generator turns the definition and rules into C#. In this example there is no hand-written C#. The plumbing comes from templates, so it is not magic: someone still has to decide the rules and test them.

## The big picture

A request passes the same path every time: who is asking, what they mean, what they may see or do, which rules apply, and only then the data. The caller chooses the question. You still decide the answer it is allowed to get.

## Where this example stands

It is a sample, not a production system. Data is held in memory, the sign-in is a stand-in, and requests are structured, not free-form chat. A hook can refuse a change but cannot yet work out a total. With a real database, some checks should be enforced there too.

A good first test in your own organisation: pick one process, write its ten steps, and mark which ones must be refused. If that list is hard to write, that is the work to do before any AI touches the data.

Foundgine: https://github.com/Foundgine/Foundgine
