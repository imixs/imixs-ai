# Comment Log Adapter

<p class="lead">When you write a Prompt Template, you can also add the comment log from the current workitem. In this way you can extend the context with additional comments made in the existing workitem. 
</p>

As a modeler, you decide where this information should appear simply by placing the tag in your Prompt Template - no additional configuration is needed.

---

## The `<comment.log />` Tag

Add the tag anywhere inside a Prompt Template:

```
<comment.log/>
```

At runtime it is replaced with the full comment log for the current workitem.

---

## Example

A Prompt Template using the tag may looks like this:

```
You are a helpful assistant supporting employees with their business requests.

Here are the workflow comments from the current request:

<comment.log/>

....
```

The output may look like this:

```
You are a helpful assistant supporting employees with their business requests.

Here are the workflow comments from the current request:

01. Aug. 2026 - 15:19 Uhr - user1: Vorgang geprüft
15. Aug. 2026 - 10:19 Uhr - user2: Reklamation bearbeitet

....
```

## Date formatting

Optional you can form change the date/time format by adding the tag `format`

See the following example:

```xml
<comment.log format="yyyy-MM-dd" />

```
