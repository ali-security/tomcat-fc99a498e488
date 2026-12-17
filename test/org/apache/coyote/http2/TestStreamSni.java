/*
 *  Licensed to the Apache Software Foundation (ASF) under one or more
 *  contributor license agreements.  See the NOTICE file distributed with
 *  this work for additional information regarding copyright ownership.
 *  The ASF licenses this file to You under the Apache License, Version 2.0
 *  (the "License"); you may not use this file except in compliance with
 *  the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
package org.apache.coyote.http2;

import org.junit.Assert;
import org.junit.Test;

import org.apache.tomcat.util.net.NioChannel;
import org.apache.tomcat.util.net.NioEndpoint;
import org.apache.tomcat.util.net.SSLHostConfig;

/**
 * Tests that the HTTP/2 <code>:authority</code> pseudo header is matched with
 * the SNI host name used for the TLS handshake.
 *
 * <p>
 * Without that matching a client can complete the TLS handshake against the
 * <code>SSLHostConfig</code> of one virtual host - for example one that does
 * not request a client certificate - and then send HTTP/2 requests for a
 * different virtual host that is protected by a <code>SSLHostConfig</code>
 * that does require one.
 */
public class TestStreamSni {

    private static Http2UpgradeHandler createHandler(String sniHostName, boolean sslEnabled,
            boolean strictSni) {
        return createHandler(sniHostName, sslEnabled, strictSni, null);
    }


    private static Http2UpgradeHandler createHandler(String sniHostName, boolean sslEnabled,
            boolean strictSni, String defaultSSLHostConfigName) {
        NioEndpoint endpoint = new NioEndpoint();
        endpoint.setSSLEnabled(sslEnabled);
        // A default configuration is always present when SSL is in use
        addSslHostConfig(endpoint, endpoint.getDefaultSSLHostConfigName());
        addSslHostConfig(endpoint, "localhost");
        addSslHostConfig(endpoint, "foobar");
        if (!strictSni) {
            Assert.assertTrue(endpoint.setProperty("strictSni", "false"));
        }
        if (defaultSSLHostConfigName != null) {
            endpoint.setDefaultSSLHostConfigName(defaultSSLHostConfigName);
        }

        NioEndpoint.NioSocketWrapper socketWrapper =
                new NioEndpoint.NioSocketWrapper(new NioChannel(null, null), endpoint);
        // The SNI host name the client sent in the TLS handshake
        socketWrapper.setSniHostName(sniHostName);

        Http2UpgradeHandler handler = new Http2UpgradeHandler(null, null, null);
        handler.setSocketWrapper(socketWrapper);
        return handler;
    }


    private static void addSslHostConfig(NioEndpoint endpoint, String hostName) {
        SSLHostConfig sslHostConfig = new SSLHostConfig();
        sslHostConfig.setHostName(hostName);
        endpoint.addSslHostConfig(sslHostConfig);
    }


    private static Stream startRequest(Http2UpgradeHandler handler) throws Exception {
        Stream stream = new Stream(Integer.valueOf(1), handler);
        stream.receivedStartOfHeaders(true);
        stream.emitHeader(":method", "GET");
        stream.emitHeader(":scheme", "https");
        stream.emitHeader(":path", "/");
        return stream;
    }


    @Test
    public void testSniHostNameExposedByHandler() {
        Http2UpgradeHandler handler = createHandler("localhost", true, true);
        Assert.assertEquals("localhost", handler.getSniHostName());
    }


    /**
     * The vulnerability. The TLS handshake selects the SSLHostConfig for
     * [localhost] but the request then claims to be for the virtual host
     * [foobar] which has a different - potentially more strictly protected -
     * SSLHostConfig. This has to be rejected.
     */
    @Test
    public void testAuthorityDoesNotMatchSniIsRejected() throws Exception {
        Stream stream = startRequest(createHandler("localhost", true, true));
        try {
            stream.emitHeader(":authority", "foobar");
            Assert.fail("The :authority [foobar] must not be accepted with the SNI host name [localhost]");
        } catch (HpackException expected) {
            // Expected
        }
    }


    @Test
    public void testAuthorityWithPortDoesNotMatchSniIsRejected() throws Exception {
        Stream stream = startRequest(createHandler("localhost", true, true));
        try {
            stream.emitHeader(":authority", "foobar:8443");
            Assert.fail("The :authority [foobar:8443] must not be accepted with the SNI host name [localhost]");
        } catch (HpackException expected) {
            // Expected
        }
    }


    /**
     * The same bypass, but attempted without sending SNI at all so that the
     * connection uses the default SSLHostConfig.
     */
    @Test
    public void testNoSniAndAuthorityIsNotTheDefaultConfigIsRejected() throws Exception {
        Stream stream = startRequest(createHandler(null, true, true));
        try {
            stream.emitHeader(":authority", "foobar");
            Assert.fail("The :authority [foobar] must not be accepted without SNI");
        } catch (HpackException expected) {
            // Expected
        }
    }


    @Test
    public void testAuthorityMatchesSniIsAllowed() throws Exception {
        Stream stream = startRequest(createHandler("localhost", true, true));
        stream.emitHeader(":authority", "localhost:8443");
        Assert.assertEquals("localhost", stream.getCoyoteRequest().serverName().toString());
        Assert.assertEquals(8443, stream.getCoyoteRequest().getServerPort());

        // Host names are not case sensitive
        stream = startRequest(createHandler("LocalHost", true, true));
        stream.emitHeader(":authority", "localhost");
        Assert.assertEquals("localhost", stream.getCoyoteRequest().serverName().toString());
    }


    @Test
    public void testHostHeaderDoesNotMatchSniIsRejected() throws Exception {
        // No :authority so the Host header is the authority
        Stream stream = startRequest(createHandler("localhost", true, true));
        try {
            stream.emitHeader("host", "foobar");
            Assert.fail("The Host [foobar] must not be accepted with the SNI host name [localhost]");
        } catch (HpackException expected) {
            // Expected
        }
    }


    @Test
    public void testHostHeaderMatchesSniIsAllowed() throws Exception {
        Stream stream = startRequest(createHandler("localhost", true, true));
        stream.emitHeader("host", "localhost:8443");
        Assert.assertEquals("localhost", stream.getCoyoteRequest().serverName().toString());
        Assert.assertEquals(8443, stream.getCoyoteRequest().getServerPort());
        // The Host header is still a request header
        Assert.assertEquals("localhost:8443",
                stream.getCoyoteRequest().getMimeHeaders().getHeader("host"));
    }


    @Test
    public void testAuthorityIsUsedWhenHostIsAlsoPresent() throws Exception {
        Stream stream = startRequest(createHandler("localhost", true, true));
        stream.emitHeader(":authority", "localhost");
        // Not used as the authority and so not matched with the SNI host name
        stream.emitHeader("host", "foobar");
        Assert.assertEquals("localhost", stream.getCoyoteRequest().serverName().toString());
    }


    @Test
    public void testAuthorityCaseDoesNotBypassSni() throws Exception {
        // [FOOBAR] is served by the [foobar] virtual host so it must not be
        // accepted on a connection that used the SNI host name [localhost]
        // even when [localhost] is the default SSLHostConfig
        Stream stream = startRequest(createHandler("localhost", true, true, "localhost"));
        try {
            stream.emitHeader(":authority", "FOOBAR");
            Assert.fail("The :authority [FOOBAR] must not be accepted with the SNI host name [localhost]");
        } catch (HpackException expected) {
            // Expected
        }
    }


    @Test
    public void testSameSslHostConfigIsAllowed() throws Exception {
        // Neither name has a dedicated configuration so both use the default
        Stream stream = startRequest(createHandler("unknown1", true, true));
        stream.emitHeader(":authority", "unknown2");
        Assert.assertEquals("unknown2", stream.getCoyoteRequest().serverName().toString());
    }


    @Test
    public void testStrictSniDisabled() throws Exception {
        // The check is opt-out for users that relied on the old behaviour
        Stream stream = startRequest(createHandler("localhost", true, false));
        stream.emitHeader(":authority", "foobar");
        Assert.assertEquals("foobar", stream.getCoyoteRequest().serverName().toString());
    }


    @Test
    public void testNotSslEnabled() throws Exception {
        // Nothing to check on a plain text (h2c) connection
        Stream stream = startRequest(createHandler(null, false, true));
        stream.emitHeader(":authority", "foobar");
        Assert.assertEquals("foobar", stream.getCoyoteRequest().serverName().toString());
    }
}
