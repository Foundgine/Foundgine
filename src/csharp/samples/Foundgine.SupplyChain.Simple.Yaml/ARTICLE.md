# Ask your business a question, without building a screen for it first

Most business software can only answer the questions someone planned for. A sales manager wants pending orders with customer names. Someone builds it. Next week she wants something slightly different, and it goes back in the queue. Now add AI assistants, which ask in ways nobody predicted.

**Open intent** is a different starting point. Instead of building one function per question, you describe your business once: what a customer is, what an order is, how they connect, which other words people use for them, and who may see or change what. A caller then says what it wants in those terms. The system checks the request against the description and the rules before anything touches your data.

Open does not mean anything goes. The caller chooses the question. You still decide the answer it is allowed to get.

## A small supply chain example

We built a sample with ten business objects: customers, orders, order lines, products, suppliers, categories, stock, warehouses, shipments and carriers. It is built on Foundgine, an open source project for .NET and Java.

One readable definition file describes them all. From it we generate the C# and Java models, the permissions and the database structure. One shared service in each language handles reading, creating, updating and deleting, so there is no separate set of code for every object.

What that looks like in practice:

- Ask for “clients” and you get customers, because the business said the two words mean the same thing.
- Two companies ask the identical question and each sees only its own records.
- A viewer asks for customer names and email addresses, and gets the names only.
- Sales can remove a line from a pending order, but cannot delete the order itself.
- The price comes from the product list, and the order total follows the lines. The request cannot set either.
- “Cancel this order” works while the order is pending. Once it has shipped, nothing changes.

## What still needs a person

Not every rule is data. “Only a pending order can be changed” and “a quantity must be above zero” are business decisions, and we wrote them by hand.

The shared service also does real work. It takes the company from the sign-in and never from the request, stops a record pointing at another company’s data, and works out prices and totals. We wrote that code in the sample. Do not assume that a definition file gives you all of them for free.

## How this compares with Hot Chocolate

Hot Chocolate is ChilliCream’s GraphQL server for .NET, and it is very good. With GraphQL, callers already choose the fields they want and can follow relationships. It also offers filtering, sorting, paging and authorization rules on types and fields.

It has moved quickly toward AI too. Version 16 added semantic introspection, which lets an AI agent search an API’s structure for the parts relevant to its task, and an adapter that offers GraphQL operations as tools through MCP, a common way of connecting AI assistants to software. So “AI can discover and call your API” is not what separates the two.

The difference is where you start.

**With Hot Chocolate you design an API.** You define the types and write the operations, especially the ones that change data. You get a well established standard, mature tooling and precise control over what you publish.

**With Foundgine you describe a business.** Names, relationships, permissions and rules sit closer together, and GraphQL, JSON, MCP and typed code can all feed the same checks. The trade-off is a younger project with a much smaller community, and its own concepts to learn.

You do not have to choose one. Foundgine includes adapters for Hot Chocolate, so GraphQL can remain the front door.

If you have a stable app with known screens and a team that knows GraphQL, Hot Chocolate on its own is the simpler choice. If many kinds of callers, including AI agents, will ask questions you cannot list in advance, and the same rules must hold for all of them, open intent is worth a trial.

## Where this sample stands

This is a sample, not a production system. The business scenarios run against data held in memory, not against a real database, and the sign-in is a stand-in for a real identity provider.

A good first test in your own organisation: pick five questions your team waits on, and write down who is allowed to know each answer. If the second part is harder than the first, that is the work to do before any AI touches the data.

Foundgine: https://github.com/Foundgine/Foundgine
