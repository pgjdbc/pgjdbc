---
title: "Calling Stored Functions and Procedures"
date: 2022-06-19T22:46:55+05:30
draft: false
weight: 5
toc: true
aliases:
    - "/documentation/head/callproc.html"
    - "/documentation/80/callproc.html"
    - "/documentation/81/callproc.html"
    - "/documentation/82/callproc.html"
    - "/documentation/83/callproc.html"
    - "/documentation/84/callproc.html"
    - "/documentation/85/callproc.html"
    - "/documentation/90/callproc.html"
    - "/documentation/91/callproc.html"
    - "/documentation/92/callproc.html"
    - "/documentation/93/callproc.html"
    - "/documentation/94/callproc.html"
---

PostgreSQL® supports two types of stored objects, functions that can return a result value and - starting from v11 - procedures
that can perform transaction control. Both types of stored objects are invoked using `CallableStatement` and the standard
JDBC escape call syntax `{call storedobject(?)}` . The `escapeSyntaxCallMode` connection property controls how the driver
transforms the call syntax to invoke functions or procedures.

The default mode, `select` , supports backwards compatibility for existing applications and supports function invocation
only. This is required to invoke a function returning void.

For new applications, use `escapeSyntaxCallMode=callIfNoReturn` to map `CallableStatements` with return values to stored
functions and `CallableStatements` without return values to stored procedures.

##### Example 6.1. Calling a built-in stored function

This example shows how to call the PostgreSQL® built-in function, `upper`, which simply converts the supplied string
argument to uppercase.

```java
CallableStatement upperFunc = conn.prepareCall("{? = call upper( ? ) }");
upperFunc.registerOutParameter(1, Types.VARCHAR);
upperFunc.setString(2, "lowercase to uppercase");
upperFunc.execute();
String upperCased = upperFunc.getString(1);
upperFunc.close();
```

## Calling a function that returns several values

The result of a function that returns a composite type or several `OUT` parameters can be read whole or field by field.
The number of parameters you register with `registerOutParameter` selects one:

| Registered OUT parameters | What the call returns                           | SQL the driver sends   |
|---------------------------|-------------------------------------------------|------------------------|
| One                       | The whole value as one `PGobject`               | `select f(...)`        |
| Two or more               | Each field in a registered parameter of its own | `select * from f(...)` |

PostgreSQL® returns such a result as one column when the function is in the select list, and as one column per field when
the function is in `FROM`. For a function that returns a scalar, such as `upper`, register one parameter.

The table applies to `{? = call f(...)}` in the `select` and `callIfNoReturn` values of
[`escapeSyntaxCallMode`](/documentation/use/#connection-parameters). The examples in this section call this function:

<!-- Keep in sync with CallprocDocumentationTest.createFunction -->

```sql
CREATE FUNCTION split_price(price numeric, OUT amount int, OUT cents int) AS
  'SELECT trunc($1)::int, (($1 - trunc($1)) * 100)::int' LANGUAGE sql;
```

### Reading each field

Register one parameter per field, in the order the function declares them. The parameter before `call` receives the
first field, and each later field takes a placeholder in the argument list:

<!-- Keep in sync with CallprocDocumentationTest.twoRegisteredOutParametersReadEachField -->

```java
try (CallableStatement call = conn.prepareCall("{? = call split_price(?, ?)}")) {
    call.registerOutParameter(1, Types.INTEGER); // amount
    call.setBigDecimal(2, new BigDecimal("12.34"));
    call.registerOutParameter(3, Types.INTEGER); // cents
    call.execute();
    int amount = call.getInt(1); // 12
    int cents = call.getInt(3);  // 34
}
```

If you register two or more parameters and their number differs from the number of fields, `execute()` fails with
`A CallableStatement was executed with an invalid number of parameters`.

A function declared `RETURNS record` without `OUT` parameters can only be read whole. With two or more registered
parameters, the server reports `a column definition list is required for functions returning "record"`.

### Reading the whole value

Register only the parameter before `call`. Use `Types.STRUCT` if the function returns a named composite type, and
`Types.OTHER` if it returns `record` or several `OUT` parameters:

<!-- Keep in sync with CallprocDocumentationTest.oneRegisteredOutParameterReadsTheWholeValue -->

```java
try (CallableStatement call = conn.prepareCall("{? = call split_price(?)}")) {
    call.registerOutParameter(1, Types.OTHER);
    call.setBigDecimal(2, new BigDecimal("12.34"));
    call.execute();
    PGobject price = (PGobject) call.getObject(1);
    String value = price.getValue(); // (12,34)
}
```

If a named composite type is registered with a type other than `Types.STRUCT`, `execute()` fails. This is the error for
`Types.OTHER`, where `2002` is `Types.STRUCT` and `1111` is `Types.OTHER`:

```text
A CallableStatement function was executed and the out parameter 1 was of type java.sql.Types=2002 however type java.sql.Types=1111 was registered.
```

A composite type with a single field is also returned whole, so register it as `Types.STRUCT`, not as the type of the
field. To get only the field, select it with a `PreparedStatement`: `SELECT (f(?)).field_name`.

Reading the whole value requires pgJDBC 42.7.16 or later.

## Obtaining a `ResultSet` from a stored function

PostgreSQL's™ stored functions can return results in two different ways. The function may return either a refcursor value
or a `SETOF` some datatype. Depending on which of these return methods are used determines how the function should be called.

### From a Function Returning `SETOF` type

Functions that return data as a set should not be called via the `CallableStatement` interface, but instead should use
the normal `Statement` or `PreparedStatement` interfaces.

##### Example 6.2. Getting `SETOF` type values from a function

```java
Statement stmt = conn.createStatement();
stmt.execute("CREATE OR REPLACE FUNCTION setoffunc() RETURNS SETOF int AS " +
    "' SELECT 1 UNION SELECT 2;' LANGUAGE sql");
ResultSet rs = stmt.executeQuery("SELECT * FROM setoffunc()");
while (rs.next()) {
    // do something
}
rs.close();
stmt.close();
```

## From a Function Returning a refcursor

When calling a function that returns a refcursor you must cast the return type of `getObject` to a ResultSet`

> **NOTE**
>
> One notable limitation of the current support for a `ResultSet` created from a refcursor is that even though it is a
> cursor backed `ResultSet` , all data will be retrieved and cached on the client. The `Statement` fetch size parameter
> described in the section called [Getting results based on a cursor](/documentation/query/#getting-results-based-on-a-cursor)
> is ignored. This limitation is a deficiency of the JDBC driver, not the server, and it is technically possible to remove
> it, we just haven't found the time.

##### Example 6.3. Getting refcursor Value From a Function

```java
// Setup function to call.
Statement stmt = conn.createStatement();
stmt.execute("CREATE OR REPLACE FUNCTION refcursorfunc() RETURNS refcursor AS '" +
    " DECLARE " +
    "    mycurs refcursor; " +
    " BEGIN " +
    "    OPEN mycurs FOR SELECT 1 UNION SELECT 2; " +
    "    RETURN mycurs; " +
    " END;' language plpgsql");
stmt.close();

// We must be inside a transaction for cursors to work.
conn.setAutoCommit(false);

// Function call.
CallableStatement func = conn.prepareCall("{? = call refcursorfunc() }");
func.registerOutParameter(1, Types.OTHER);
func.execute();
ResultSet results = (ResultSet) func.getObject(1);
while (results.next()) {
    // do something with the results.
}
results.close();
func.close();
```

It is also possible to treat the refcursor return value as a cursor name directly.
To do this, use the `getString` of `ResultSet` . With the underlying cursor name,
you are free to directly use cursor commands on it, such as `FETCH` and `MOVE` .

##### Example 6.4. Treating refcursor as a cursor name

```java
conn.setAutoCommit(false);
CallableStatement func = conn.prepareCall("{? = call refcursorfunc() }");
func.registerOutParameter(1, Types.OTHER);
func.execute();
String cursorName = func.getString(1);
func.close();
```

##### Example 6.5. Calling a stored procedure

This example shows how to call a PostgreSQL® procedure that uses transaction control.

```java
// set up a connection
String url = "jdbc:postgresql://localhost/test";
Properties props = new Properties();
...other properties...
    // Ensure EscapeSyntaxCallmode property set to support procedures if no return value
    props.setProperty("escapeSyntaxCallMode", "callIfNoReturn");
Connection con = DriverManager.getConnection(url, props);

// Setup procedure to call.
Statement stmt = con.createStatement();
stmt.execute("CREATE TEMP TABLE temp_val ( some_val bigint )");
stmt.execute("CREATE OR REPLACE PROCEDURE commitproc(a INOUT bigint) AS '" +
    " BEGIN " +
    "    INSERT INTO temp_val values(a); " +
    "    COMMIT; " +
    " END;' LANGUAGE plpgsql");
stmt.close();

// As of v11, we must be outside a transaction for procedures with transactions to work.
con.setAutoCommit(true);

// Procedure call with transaction
CallableStatement proc = con.prepareCall("{call commitproc( ? )}");
proc.setInt(1, 100);
proc.execute();
proc.close();
```
