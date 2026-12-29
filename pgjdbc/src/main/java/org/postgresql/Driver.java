/*
 * Copyright (c) 2003, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql;

import static org.postgresql.util.internal.Nullness.castNonNull;

import org.postgresql.jdbc.PgConnection;
import org.postgresql.jdbc.ResourceLock;
import org.postgresql.jdbcurlresolver.PgPassParser;
import org.postgresql.jdbcurlresolver.PgServiceConfParser;
import org.postgresql.util.DriverInfo;
import org.postgresql.util.GT;
import org.postgresql.util.HostSpec;
import org.postgresql.util.ObjectFactory;
import org.postgresql.util.PGPropertyUtil;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;
import org.postgresql.util.SharedTimer;
import org.postgresql.util.URLCoder;
import org.postgresql.util.internal.JdbcUrlMasker;

import org.checkerframework.checker.nullness.qual.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.security.PrivilegedActionException;
import java.security.PrivilegedExceptionAction;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.Objects;
import java.util.Properties;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The Java SQL framework allows for multiple database drivers. Each driver should supply a class
 * that implements the Driver interface
 *
 * <p>The DriverManager will try to load as many drivers as it can find and then for any given
 * connection request, it will ask each driver in turn to try to connect to the target URL.</p>
 *
 * <p>It is strongly recommended that each Driver class should be small and standalone so that the
 * Driver class can be loaded and queried without bringing in vast quantities of supporting code.</p>
 *
 * <p>When a Driver class is loaded, it should create an instance of itself and register it with the
 * DriverManager. This means that a user can load and register a driver by doing
 * Class.forName("foo.bah.Driver")</p>
 *
 * @see org.postgresql.PGConnection
 * @see java.sql.Driver
 */
public class Driver implements java.sql.Driver {

  private static @Nullable Driver registeredDriver;
  private static final Logger PARENT_LOGGER = Logger.getLogger("org.postgresql");
  private static final Logger LOGGER = Logger.getLogger("org.postgresql.Driver");
  private static final SharedTimer SHARED_TIMER = new SharedTimer();

  static {
    try {
      // moved the registerDriver from the constructor to here
      // because some clients call the driver themselves (I know, as
      // my early jdbc work did - and that was based on other examples).
      // Placing it here, means that the driver is registered once only.
      register();
    } catch (SQLException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  // Helper to retrieve default properties from classloader resource
  // properties files.
  private @Nullable Properties defaultProperties;

  private final ResourceLock lock = new ResourceLock();

  private Properties getDefaultProperties() throws IOException {
    try (ResourceLock ignore = lock.obtain()) {
      if (defaultProperties != null) {
        return defaultProperties;
      }

      // Make sure we load properties with the maximum possible privileges.
      try {
        defaultProperties =
            doPrivileged(new PrivilegedExceptionAction<Properties>() {
              @Override
              public Properties run() throws IOException {
                return loadDefaultProperties();
              }
            });
      } catch (PrivilegedActionException e) {
        Exception ex = e.getException();
        if (ex instanceof IOException) {
          throw (IOException) ex;
        }
        throw new RuntimeException(e);
      } catch (Throwable e) {
        if (e instanceof IOException) {
          throw (IOException) e;
        }
        if (e instanceof RuntimeException) {
          throw (RuntimeException) e;
        }
        if (e instanceof Error) {
          throw (Error) e;
        }
        throw new RuntimeException(e);
      }

      return defaultProperties;
    }
  }

  private static <T> T doPrivileged(PrivilegedExceptionAction<T> action) throws Throwable {
    try {
      Class<?> accessControllerClass = Class.forName("java.security.AccessController", true,
          Driver.class.getClassLoader());
      Method doPrivileged = accessControllerClass.getMethod("doPrivileged",
          PrivilegedExceptionAction.class);
      //noinspection unchecked
      return (T) doPrivileged.invoke(null, action);
    } catch (ClassNotFoundException e) {
      return action.run();
    } catch (InvocationTargetException e) {
      throw castNonNull(e.getCause());
    }
  }

  private Properties loadDefaultProperties() throws IOException {
    Properties merged = new Properties();

    try {
      PGProperty.USER.set(merged, System.getProperty("user.name"));
    } catch (SecurityException se) {
      // We're just trying to set a default, so if we can't
      // it's not a big deal.
    }

    // If we are loaded by the bootstrap classloader, getClassLoader()
    // may return null. In that case, try to fall back to the system
    // classloader.
    //
    // We should not need to catch SecurityException here as we are
    // accessing either our own classloader, or the system classloader
    // when our classloader is null. The ClassLoader javadoc claims
    // neither case can throw SecurityException.
    ClassLoader cl = getClass().getClassLoader();
    if (cl == null) {
      LOGGER.log(Level.FINE, "Can''t find our classloader for the Driver; "
          + "attempt to use the system class loader");
      cl = ClassLoader.getSystemClassLoader();
    }

    if (cl == null) {
      LOGGER.log(Level.WARNING, "Can''t find a classloader for the Driver; not loading driver "
          + "configuration from org/postgresql/driverconfig.properties");
      return merged; // Give up on finding defaults.
    }

    LOGGER.log(Level.FINE, "Loading driver configuration via classloader {0}", cl);

    // When loading the driver config files we don't want settings found
    // in later files in the classpath to override settings specified in
    // earlier files. To do this we've got to read the returned
    // Enumeration into temporary storage.
    ArrayList<URL> urls = new ArrayList<>();
    Enumeration<URL> urlEnum = cl.getResources("org/postgresql/driverconfig.properties");
    while (urlEnum.hasMoreElements()) {
      urls.add(urlEnum.nextElement());
    }

    for (int i = urls.size() - 1; i >= 0; i--) {
      URL url = urls.get(i);
      LOGGER.log(Level.FINE, "Loading driver configuration from: {0}", url);
      InputStream is = url.openStream();
      merged.load(is);
      is.close();
    }

    return merged;
  }

  /**
   * Try to make a database connection to the given URL. The driver should return "null" if it
   * realizes it is the wrong kind of driver to connect to the given URL. This will be common, as
   * when the JDBC driverManager is asked to connect to a given URL, it passes the URL to each
   * loaded driver in turn.
   *
   * <p>The driver should raise an SQLException if it is the right driver to connect to the given URL,
   * but has trouble connecting to the database.</p>
   *
   * <p>The java.util.Properties argument can be used to pass arbitrary string tag/value pairs as
   * connection arguments.</p>
   *
   * <ul>
   * <li>user - (required) The user to connect as</li>
   * <li>password - (optional) The password for the user</li>
   * <li>ssl -(optional) Use SSL when connecting to the server</li>
   * <li>readOnly - (optional) Set connection to read-only by default</li>
   * <li>charSet - (optional) The character set to be used for converting to/from
   * the database to unicode. If multibyte is enabled on the server then the character set of the
   * database is used as the default, otherwise the jvm character encoding is used as the default.
   * This value is only used when connecting to a 7.2 or older server.</li>
   * <li>loglevel - (optional) Enable logging of messages from the driver. The value is an integer
   * from 0 to 2 where: OFF = 0, INFO =1, DEBUG = 2 The output is sent to
   * DriverManager.getPrintWriter() if set, otherwise it is sent to System.out.</li>
   * <li>compatible - (optional) This is used to toggle between different functionality
   * as it changes across different releases of the jdbc driver code. The values here are versions
   * of the jdbc client and not server versions. For example in 7.1 get/setBytes worked on
   * LargeObject values, in 7.2 these methods were changed to work on bytea values. This change in
   * functionality could be disabled by setting the compatible level to be "7.1", in which case the
   * driver will revert to the 7.1 functionality.</li>
   * </ul>
   *
   * <p>Normally, at least "user" and "password" properties should be included in the properties. For a
   * list of supported character encoding , see
   * http://java.sun.com/products/jdk/1.2/docs/guide/internat/encoding.doc.html Note that you will
   * probably want to have set up the Postgres database itself to use the same encoding, with the
   * {@code -E <encoding>} argument to createdb.</p>
   *
   * <p>Our protocol takes the forms:</p>
   *
   * <pre>
   *  jdbc:postgresql://host:port/database?param1=val1&amp;...
   * </pre>
   *
   * @param url the URL of the database to connect to
   * @param info a list of arbitrary tag/value pairs as connection arguments
   * @return a connection to the URL or null if it isnt us
   * @throws SQLException if a database access error occurs or the url is
   *         {@code null}
   * @see java.sql.Driver#connect
   */
  @Override
  public @Nullable Connection connect(String url, @Nullable Properties info) throws SQLException {
    if (url == null) {
      throw new SQLException("url is null");
    }
    // get defaults
    Properties defaults;

    if (!url.startsWith("jdbc:postgresql:")) {
      return null;
    }
    try {
      defaults = getDefaultProperties();
    } catch (IOException ioe) {
      throw new PSQLException(GT.tr("Error loading default settings from driverconfig.properties"),
          PSQLState.UNEXPECTED_ERROR, ioe);
    }

    // override defaults with provided properties
    Properties props = new Properties(defaults);
    if (info != null) {
      Set<String> e = info.stringPropertyNames();
      for (String propName : e) {
        String propValue = info.getProperty(propName);
        if (propValue == null) {
          throw new PSQLException(
              GT.tr("Properties for the driver contains a non-string value for the key {0}",
                  propName),
              PSQLState.UNEXPECTED_ERROR);
        }
        props.setProperty(propName, propValue);
      }
    }
    // parse URL and add more properties
    if ((props = parseURL(url, props)) == null) {
      String maskedUrl = JdbcUrlMasker.maskUserSuppliedUrl(url);
      if (JdbcUrlMasker.findUserInfoEnd(url) != -1) {
        throw new PSQLException(
            GT.tr("Unable to parse URL {0}: user:password@ before the host is not supported; use the"
                + " user and password parameters instead", maskedUrl),
            PSQLState.UNEXPECTED_ERROR);
      }
      throw new PSQLException(
          GT.tr("Unable to parse URL {0}", maskedUrl),
          PSQLState.UNEXPECTED_ERROR);
    }
    try {

      if (LOGGER.isLoggable(Level.FINE)) {
        LOGGER.log(Level.FINE, "Connecting with URL: {0}", JdbcUrlMasker.maskUserSuppliedUrl(url));
      }

      // Enforce login timeout, if specified, by handing the connection
      // attempt to an Executor, which must run it on a thread other than
      // this one. If we hit the timeout without the connection completing,
      // we abandon the connection attempt in the calling thread and try to
      // cancel the worker thread. If cancellation does not take effect
      // immediately, the worker cleans up any connection it manages to
      // establish after abandonment. See ConnectTask for more details.
      long timeout = timeout(props);
      if (timeout <= 0) {
        return makeConnection(url, props);
      }

      ConnectTask ct = new ConnectTask(url, props);
      Executor executor = resolveConnectExecutor(props);
      executor.execute(ct);
      return ct.getResult(timeout);
    } catch (PSQLException ex1) {
      LOGGER.log(Level.FINE, "Connection error: ", ex1);
      // re-throw the exception, otherwise it will be caught next, and a
      // org.postgresql.unusual error will be returned instead.
      throw ex1;
    } catch (Exception ex2) {
      if ("java.security.AccessControlException".equals(ex2.getClass().getName())) {
        // java.security.AccessControlException has been deprecated for removal, so compare the class name
        throw new PSQLException(
            GT.tr(
                "Your security policy has prevented the connection from being attempted.  You probably need to grant the connect java.net.SocketPermission to the database server host and port that you wish to connect to."),
            PSQLState.UNEXPECTED_ERROR, ex2);
      }
      LOGGER.log(Level.FINE, "Unexpected connection error: ", ex2);
      throw new PSQLException(
          GT.tr(
              "Something unusual has occurred to cause the driver to fail. Please report this exception."),
          PSQLState.UNEXPECTED_ERROR, ex2);
    }
  }

  /**
   *  this is an empty method left here for graalvm
   *  we removed the ability to setup the logger from properties
   *  due to a security issue
   * @param props Connection Properties
   */
  @SuppressWarnings({"MethodCanBeStatic", "UnusedMethod"})
  private void setupLoggerFromProperties(@SuppressWarnings("UnusedVariable") Properties props) {
  }

  /**
   * Perform a connect in a separate thread; supports getting the results from the original thread
   * while enforcing a login timeout.
   *
   * <p>If the caller times out or is interrupted, we mark the attempt as abandoned and try to
   * cancel the worker thread. Cancellation is best-effort: if the connection attempt does not stop
   * immediately, the worker closes any connection it manages to establish after abandonment so that
   * it does not leak.</p>
   */
  private static class ConnectTask implements Runnable {
    private volatile boolean abandoned;
    private final AtomicReference<@Nullable Connection> establishedConnection = new AtomicReference<>();
    private final FutureTask<Connection> futureTask;

    ConnectTask(String url, Properties props) {
      this.futureTask = new FutureTask<>(() -> {
        Connection conn = makeConnection(url, props);
        establishedConnection.set(conn);
        if (abandoned && establishedConnection.compareAndSet(conn, null)) {
          closeConnection(conn);
        }
        return conn;
      });
    }

    @Override
    public void run() {
      futureTask.run();
    }

    /**
     * Get the connection result from this (assumed running) task. If the timeout is reached
     * without a result being available, a SQLException is thrown.
     *
     * @param timeout timeout in milliseconds
     * @return the new connection, if successful
     * @throws SQLException if a connection error occurs or the timeout is reached
     */
    Connection getResult(long timeout) throws SQLException {
      try {
        return futureTask.get(timeout, TimeUnit.MILLISECONDS);
      } catch (TimeoutException te) {
        abandon();
        throw new PSQLException(GT.tr("Connection attempt timed out."),
            PSQLState.CONNECTION_UNABLE_TO_CONNECT);
      } catch (InterruptedException ie) {
        abandon();

        // reset the interrupt flag
        Thread.currentThread().interrupt();

        // throw an unchecked exception which will hopefully not be ignored by the calling code
        throw new RuntimeException(GT.tr("Interrupted while attempting to connect."));
      } catch (ExecutionException ee) {
        Throwable resultException = ee.getCause();
        if (resultException instanceof SQLException) {
          resultException.fillInStackTrace();
          throw (SQLException) resultException;
        } else {
          throw new PSQLException(
              GT.tr(
                  "Something unusual has occurred to cause the driver to fail. Please report this exception."),
              PSQLState.UNEXPECTED_ERROR, resultException);
        }
      }
    }

    private void abandon() {
      abandoned = true;
      futureTask.cancel(true);
      closeConnection(establishedConnection.getAndSet(null));
    }

    private static void closeConnection(@Nullable Connection conn) {
      if (conn != null) {
        try {
          conn.close();
        } catch (SQLException ignored) {
          // best-effort cleanup after abandonment
        }
      }
    }
  }

  /**
   * Create a connection from URL and properties. Always does the connection work in the current
   * thread without enforcing a timeout, regardless of any timeout specified in the properties.
   *
   * @param url the original URL
   * @param props the parsed/defaulted connection properties
   * @return a new connection
   * @throws SQLException if the connection could not be made
   */
  private static Connection makeConnection(String url, Properties props) throws SQLException {
    return new PgConnection(hostSpecs(props), props, url);
  }

  /**
   * Returns true if the driver thinks it can open a connection to the given URL. Typically, drivers
   * will return true if they understand the subprotocol specified in the URL and false if they
   * don't. Our protocols start with jdbc:postgresql:
   *
   * @param url the URL of the driver
   * @return true if this driver accepts the given URL
   * @see java.sql.Driver#acceptsURL
   */
  @Override
  public boolean acceptsURL(String url) {
    Objects.requireNonNull(url, "url");
    return parseURL(url, null) != null;
  }

  /**
   * The getPropertyInfo method is intended to allow a generic GUI tool to discover what properties
   * it should prompt a human for in order to get enough information to connect to a database.
   *
   * <p>Note that depending on the values the human has supplied so far, additional values may become
   * necessary, so it may be necessary to iterate through several calls to getPropertyInfo</p>
   *
   * @param url the Url of the database to connect to
   * @param info a proposed list of tag/value pairs that will be sent on connect open.
   * @return An array of DriverPropertyInfo objects describing possible properties. This array may
   *         be an empty array if no properties are required
   * @see java.sql.Driver#getPropertyInfo
   */
  @Override
  public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
    Properties copy = new Properties(info);
    Properties parse = parseURL(url, copy);
    if (parse != null) {
      copy = parse;
    }

    PGProperty[] knownProperties = PGProperty.values();
    DriverPropertyInfo[] props = new DriverPropertyInfo[knownProperties.length];
    for (int i = 0; i < props.length; i++) {
      props[i] = knownProperties[i].toDriverPropertyInfo(copy);
    }

    return props;
  }

  @Override
  public int getMajorVersion() {
    return DriverInfo.MAJOR_VERSION;
  }

  @Override
  public int getMinorVersion() {
    return DriverInfo.MINOR_VERSION;
  }

  /**
   * Returns the server version series of this driver and the specific build number.
   *
   * @return JDBC driver version
   * @deprecated use {@link #getMajorVersion()} and {@link #getMinorVersion()} instead
   */
  @Deprecated
  public static String getVersion() {
    return DriverInfo.DRIVER_FULL_NAME;
  }

  /**
   * Report whether the driver is a genuine JDBC compliant driver. A driver may only report "true"
   * here if it passes the JDBC compliance tests, otherwise it is required to return false. JDBC
   * compliance requires full support for the JDBC API and full support for SQL 92 Entry Level.
   *
   * <p>For PostgreSQL, this is not yet possible, as we are not SQL92 compliant (yet).</p>
   */
  @Override
  public boolean jdbcCompliant() {
    return false;
  }

  /**
   * Constructs a new DriverURL, splitting the specified URL into its component parts.
   *
   * @param url JDBC URL to parse
   * @param defaults Default properties
   * @return Properties with elements added from the url
   */
  public static @Nullable Properties parseURL(String url, @Nullable Properties defaults) {
    // priority 1 - URL values
    Properties priority1Url = new Properties();
    // priority 2 - Properties given as argument to DriverManager.getConnection()
    // argument "defaults" EXCLUDING defaults
    // priority 3 - Values retrieved by "service"
    Properties priority3Service = new Properties();
    // priority 4 - Properties loaded by Driver.loadDefaultProperties() (user, org/postgresql/driverconfig.properties)
    // argument "defaults" INCLUDING defaults
    // priority 5 - PGProperty defaults for PGHOST, PGPORT, PGDBNAME

    String urlServer = url;
    String urlArgs = "";

    int qPos = url.indexOf('?');
    if (qPos != -1) {
      urlServer = url.substring(0, qPos);
      urlArgs = url.substring(qPos + 1);
    }

    if (!urlServer.startsWith("jdbc:postgresql:")) {
      LOGGER.log(Level.FINE, "JDBC URL does not start with \"jdbc:postgresql:\"");
      return null;
    }
    urlServer = urlServer.substring("jdbc:postgresql:".length());

    // libpq accepts a user:password@ part before the host, the driver does not
    if (JdbcUrlMasker.findUserInfoEnd(url) != -1) {
      LOGGER.log(Level.WARNING,
          "JDBC URL must not contain user:password@ before the host: use the user and password"
              + " parameters instead");
      return null;
    }

    // A password with a raw "/" and then "?" puts its "@" into a parameter name, which no real name
    // holds. Refuse such a URL rather than connect to the host and port the password starts with
    String[] args = urlArgs.split("&");
    for (String token : args) {
      int pos = token.indexOf('=');
      String name = pos == -1 ? token : token.substring(0, pos);
      if (name.indexOf('@') != -1 || name.indexOf('/') != -1) {
        LOGGER.log(Level.WARNING,
            "JDBC URL must not contain @ or / in a parameter name; if the URL has user:password@"
                + " before the host, use the user and password parameters instead");
        return null;
      }
    }

    if ("//".equals(urlServer) || "///".equals(urlServer)) {
      urlServer = "";
    } else if (urlServer.startsWith("//")) {
      urlServer = urlServer.substring(2);
      long slashCount = urlServer.chars().filter(ch -> ch == '/').count();
      if (slashCount > 1) {
        LOGGER.log(Level.WARNING, "JDBC URL contains too many / characters: {0}",
            JdbcUrlMasker.maskUserSuppliedUrl(url));
        return null;
      }
      int slash = urlServer.indexOf('/');
      if (slash == -1) {
        LOGGER.log(Level.WARNING, "JDBC URL must contain a / at the end of the host or port: {0}",
            JdbcUrlMasker.maskUserSuppliedUrl(url));
        return null;
      }
      if (!urlServer.endsWith("/")) {
        String dbName = decodeDatabaseName(urlServer.substring(slash + 1));
        if (dbName == null) {
          return null;
        }
        PGProperty.PG_DBNAME.set(priority1Url, dbName);
      }
      urlServer = urlServer.substring(0, slash);

      String[] addresses = urlServer.split(",");
      StringBuilder hosts = new StringBuilder();
      StringBuilder ports = new StringBuilder();
      for (String address : addresses) {
        int portIdx = address.lastIndexOf(':');
        if (portIdx != -1 && address.lastIndexOf(']') < portIdx) {
          String portStr = address.substring(portIdx + 1);
          ports.append(portStr);
          CharSequence hostStr = address.subSequence(0, portIdx);
          if (hostStr.length() == 0) {
            hosts.append(PGProperty.PG_HOST.getDefaultValue());
          } else {
            hosts.append(hostStr);
          }
        } else {
          ports.append(PGProperty.PG_PORT.getDefaultValue());
          hosts.append(address);
        }
        ports.append(',');
        hosts.append(',');
      }
      ports.setLength(ports.length() - 1);
      hosts.setLength(hosts.length() - 1);
      PGProperty.PG_HOST.set(priority1Url, hosts.toString());
      PGProperty.PG_PORT.set(priority1Url, ports.toString());
    } else if (urlServer.startsWith("/")) {
      return null;
    } else {
      String dbName = decodeDatabaseName(urlServer);
      if (dbName == null) {
        return null;
      }
      PGProperty.PG_DBNAME.set(priority1Url, dbName);
    }

    // parse the args part of the url
    String serviceName = null;
    for (String token : args) {
      if (token.isEmpty()) {
        continue;
      }
      int pos = token.indexOf('=');
      if (pos == -1) {
        priority1Url.setProperty(token, "");
      } else {
        String pName = PGPropertyUtil.translatePGServiceToPGProperty(token.substring(0, pos));
        String pValue;
        try {
          pValue = URLCoder.decode(token.substring(pos + 1));
        } catch (IllegalArgumentException e) {
          // The value may be a credential, so only the parameter name is logged
          LOGGER.log(Level.FINE, "URL parameter [{0}] could not be decoded", pName);
          return null;
        }
        if (PGProperty.SERVICE.getName().equals(pName)) {
          serviceName = pValue;
        } else {
          priority1Url.setProperty(pName, pValue);
        }
      }
    }

    // The service can also be given in the Properties, the URL takes precedence.
    if (serviceName == null && defaults != null) {
      serviceName = PGProperty.SERVICE.getOrDefault(defaults);
    }

    // load pg_service.conf
    if (serviceName != null) {
      LOGGER.log(Level.FINE, "Processing option [?service={0}]", serviceName);
      Properties result = PgServiceConfParser.getServiceProperties(serviceName);
      if (result == null) {
        LOGGER.log(Level.WARNING, "Definition of service [{0}] not found", serviceName);
        return null;
      }
      priority3Service.putAll(result);
    }

    // combine result based on order of priority
    Properties result = new Properties();
    result.putAll(priority1Url);
    if (defaults != null) {
      // priority 2 - forEach() returns all entries EXCEPT defaults
      defaults.forEach(result::putIfAbsent);
    }
    priority3Service.forEach(result::putIfAbsent);
    if (defaults != null) {
      // priority 4 - stringPropertyNames() returns all entries INCLUDING defaults
      defaults.stringPropertyNames().forEach(s -> result.putIfAbsent(s, castNonNull(defaults.getProperty(s))));
    }
    // priority 5 - PGProperty defaults for PGHOST, PGPORT, PGDBNAME
    result.putIfAbsent(PGProperty.PG_PORT.getName(), castNonNull(PGProperty.PG_PORT.getDefaultValue()));
    result.putIfAbsent(PGProperty.PG_HOST.getName(), castNonNull(PGProperty.PG_HOST.getDefaultValue()));
    if (PGProperty.USER.getOrDefault(result) != null) {
      result.putIfAbsent(PGProperty.PG_DBNAME.getName(), castNonNull(PGProperty.USER.getOrDefault(result)));
    }

    // consistency check
    if (!PGPropertyUtil.propertiesConsistencyCheck(result)) {
      return null;
    }

    // try to load .pgpass if password is missing
    if (PGProperty.PASSWORD.getOrDefault(result) == null) {
      String password = PgPassParser.getPassword(
          PGProperty.PG_HOST.getOrDefault(result), PGProperty.PG_PORT.getOrDefault(result), PGProperty.PG_DBNAME.getOrDefault(result), PGProperty.USER.getOrDefault(result)
      );
      if (password != null && !password.isEmpty()) {
        PGProperty.PASSWORD.set(result, password);
      }
    }
    //
    return result;
  }

  /**
   * Decodes the database name of a JDBC URL, or logs the failure and returns {@code null}. Neither
   * the name nor the decoding error, which quotes the invalid escape, is logged: the name may be a
   * part of a password, as in {@code jdbc:postgresql://user:pass/wo%zz@host}.
   */
  private static @Nullable String decodeDatabaseName(String encoded) {
    try {
      return URLCoder.decode(encoded);
    } catch (IllegalArgumentException e) {
      LOGGER.log(Level.FINE, "JDBC URL database name could not be decoded");
      return null;
    }
  }

  /**
   * @return the address portion of the URL
   */
  private static HostSpec[] hostSpecs(Properties props) {
    String[] hosts = castNonNull(PGProperty.PG_HOST.getOrDefault(props)).split(",");
    String[] ports = castNonNull(PGProperty.PG_PORT.getOrDefault(props)).split(",");
    String localSocketAddress = PGProperty.LOCAL_SOCKET_ADDRESS.getOrDefault(props);
    HostSpec[] hostSpecs = new HostSpec[hosts.length];
    for (int i = 0; i < hostSpecs.length; i++) {
      hostSpecs[i] = new HostSpec(hosts[i], Integer.parseInt(ports[i]), localSocketAddress);
    }
    return hostSpecs;
  }

  private static final Executor DEFAULT_EXECUTOR = r -> {
    Thread thread = new Thread(r, "PostgreSQL JDBC driver connection thread");
    thread.setDaemon(true); // Don't prevent the VM from shutting down
    thread.start();
  };

  private static Executor resolveConnectExecutor(Properties props)
      throws PSQLException {
    String className = PGProperty.CONNECT_EXECUTOR.getOrDefault(props);
    if (className == null || className.isEmpty()) {
      return DEFAULT_EXECUTOR;
    }
    try {
      return ObjectFactory.instantiate(Executor.class, className, props, true,
          PGProperty.CONNECT_EXECUTOR_ARG.getOrDefault(props));
    } catch (Exception ex) {
      throw new PSQLException(
          GT.tr("Could not instantiate connectExecutor: {0}", className),
          PSQLState.INVALID_PARAMETER_VALUE, ex);
    }
  }

  /**
   * @return the timeout from the URL, in milliseconds
   */
  private static long timeout(Properties props) {
    String timeout = PGProperty.LOGIN_TIMEOUT.getOrDefault(props);
    if (timeout != null) {
      try {
        return (long) (Float.parseFloat(timeout) * 1000);
      } catch (NumberFormatException e) {
        LOGGER.log(Level.WARNING, "Couldn''t parse loginTimeout value: {0}", timeout);
      }
    }
    return (long) DriverManager.getLoginTimeout() * 1000;
  }

  /**
   * This method was added in v6.5, and simply throws an SQLException for an unimplemented method. I
   * decided to do it this way while implementing the JDBC2 extensions to JDBC, as it should help
   * keep the overall driver size down. It now requires the call Class and the function name to help
   * when the driver is used with closed software that don't report the stack trace
   *
   * @param callClass the call Class
   * @param functionName the name of the unimplemented function with the type of its arguments
   * @return PSQLException with a localized message giving the complete description of the
   *         unimplemented function
   */
  public static SQLFeatureNotSupportedException notImplemented(Class<?> callClass,
      String functionName) {
    return new SQLFeatureNotSupportedException(
        GT.tr("Method {0} is not yet implemented.", callClass.getName() + "." + functionName),
        PSQLState.NOT_IMPLEMENTED.getState());
  }

  @Override
  public Logger getParentLogger() {
    return PARENT_LOGGER;
  }

  public static SharedTimer getSharedTimer() {
    return SHARED_TIMER;
  }

  /**
   * Register the driver against {@link DriverManager}. This is done automatically when the class is
   * loaded. Dropping the driver from DriverManager's list is possible using {@link #deregister()}
   * method.
   *
   * @throws IllegalStateException if the driver is already registered
   * @throws SQLException if registering the driver fails
   */
  public static void register() throws SQLException {
    if (isRegistered()) {
      throw new IllegalStateException(
          "Driver is already registered. It can only be registered once.");
    }
    Driver registeredDriver = new Driver();
    DriverManager.registerDriver(registeredDriver);
    Driver.registeredDriver = registeredDriver;
  }

  /**
   * According to JDBC specification, this driver is registered against {@link DriverManager} when
   * the class is loaded. To avoid leaks, this method allow unregistering the driver so that the
   * class can be gc'ed if necessary.
   *
   * @throws IllegalStateException if the driver is not registered
   * @throws SQLException if deregistering the driver fails
   */
  public static void deregister() throws SQLException {
    if (registeredDriver == null) {
      throw new IllegalStateException(
          "Driver is not registered (or it has not been registered using Driver.register() method)");
    }
    DriverManager.deregisterDriver(registeredDriver);
    registeredDriver = null;
    // Release the cached localized message bundle. A class-based translation bundle (for example
    // messages_tr) otherwise keeps this classloader alive through the JVM-wide ResourceBundle cache,
    // which defeats the very purpose of deregistering the driver. The no-arg clearCache() clears the
    // entries for this caller's classloader, which is the one GT used to load the bundle.
    ResourceBundle.clearCache();
  }

  /**
   * @return {@code true} if the driver is registered against {@link DriverManager}
   */
  public static boolean isRegistered() {
    return registeredDriver != null;
  }
}
