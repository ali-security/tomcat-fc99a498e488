/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.tomcat.util.net;

import java.io.File;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import javax.net.ssl.SSLException;

import org.junit.Assert;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;

import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;

/*
 * The client certificates used by this test (user3-crl.jks is valid, user2 in
 * user2-crl.jks is revoked in populated-crl.pem) and the CRLs are issued by the
 * CRL test CA (crl-ca.jks / crl-ca-cert.pem).
 */
@RunWith(Parameterized.class)
public class TestCrlSupport extends TomcatBaseTest {

    private static final Boolean[] BOOLEANS = new Boolean[] { Boolean.TRUE, Boolean.FALSE };

    @Parameters(name = "{0} with OpenSSL trust {2}, revoked cert {4}, CRL {5}")
    public static Collection<Object[]> parameters() {
        List<Object[]> parameterSets = new ArrayList<>();
        for (Boolean clientCertificateIsRevoked : BOOLEANS) {
            for (Boolean crlIsPopulated : BOOLEANS) {
                parameterSets.add(new Object[] { "JSSE", Boolean.FALSE, Boolean.FALSE,
                        "org.apache.tomcat.util.net.jsse.JSSEImplementation", clientCertificateIsRevoked, crlIsPopulated});
                parameterSets.add(new Object[] { "OpenSSL", Boolean.TRUE, Boolean.TRUE,
                        "org.apache.tomcat.util.net.openssl.OpenSSLImplementation", clientCertificateIsRevoked, crlIsPopulated });
                parameterSets.add(new Object[] { "OpenSSL", Boolean.TRUE, Boolean.FALSE,
                        "org.apache.tomcat.util.net.openssl.OpenSSLImplementation", clientCertificateIsRevoked, crlIsPopulated });
            }
        }

        return parameterSets;
    }

    @Parameter(0)
    public String connectorName;

    @Parameter(1)
    public boolean useOpenSSL;

    @Parameter(2)
    public boolean useOpenSSLTrust;

    @Parameter(3)
    public String sslImplementationName;

    @Parameter(4)
    public boolean clientCertificateIsRevoked;

    @Parameter(5)
    public boolean crlIsPopulated;


    @Override
    public void setUp() throws Exception {
        super.setUp();
        Tomcat tomcat = getTomcatInstance();
        /*
         * tcnative 1.2.17 (the version used by this branch's CI) crashes the
         * JVM inside SSLContext.setCARevocation() whenever a CRL file is loaded
         * natively - including the unchanged AprEndpoint code path. Only run the
         * variants that load the CRL natively (OpenSSL trust / APR connector)
         * when tomcat.test.openssl.crl=true is set with a fixed tcnative.
         */
        boolean nativeCrl = useOpenSSL && (useOpenSSLTrust ||
                tomcat.getConnector().getProtocolHandlerClassName().contains("Apr"));
        Assume.assumeTrue("tcnative native CRL loading not enabled (set tomcat.test.openssl.crl=true)",
                !nativeCrl || Boolean.getBoolean("tomcat.test.openssl.crl"));
        TesterSupport.configureClientCertContext(tomcat, TesterSupport.CLIENT_CRL_VALID_JKS,
                TesterSupport.CLIENT_CRL_JKS);
        TesterSupport.configureSSLImplementation(tomcat, sslImplementationName, useOpenSSL);

        SSLHostConfig sslHostConfig = tomcat.getConnector().findSslHostConfigs()[0];
        /*
         * Request the client certificate during the initial handshake so it is
         * always verified against the trusted CA and the CRL (renegotiation is
         * not supported by all connectors).
         */
        sslHostConfig.setCertificateVerification("required");
        // Trust the CA that issued the client certificates and the CRLs
        if (useOpenSSLTrust || tomcat.getConnector().getProtocolHandlerClassName().contains("Apr")) {
            sslHostConfig.setTruststoreFile(null);
            sslHostConfig.setCaCertificateFile(new File(TesterSupport.CRL_CA_CERT_PEM).getAbsolutePath());
        } else {
            sslHostConfig.setTruststoreFile(new File(TesterSupport.CRL_CA_JKS).getAbsolutePath());
        }
        // Configure the CRL
        if (crlIsPopulated) {
            sslHostConfig.setCertificateRevocationListFile(new File(TesterSupport.POPULATED_CRL).getAbsolutePath());
        } else {
            sslHostConfig.setCertificateRevocationListFile(new File(TesterSupport.EMPTY_CRL).getAbsolutePath());
        }
    }


    @Test
    public void testCrlClient() throws Exception {
        if (clientCertificateIsRevoked) {
            TesterSupport.configureClientSsl(TesterSupport.CLIENT_CRL_JKS);
        } else {
            TesterSupport.configureClientSsl(TesterSupport.CLIENT_CRL_VALID_JKS);
        }

        getTomcatInstance().start();

        // Protected resource
        String body;
        try {
            ByteChunk res = getUrl("https://localhost:" + getPort() + "/protected");
            body = res.toString();
        } catch (SSLException | SocketException e) {
            // May be observed when client certificate is rejected
            body = "FAILED";
        }

        if (!clientCertificateIsRevoked || !crlIsPopulated) {
            Assert.assertEquals("OK-" + TesterSupport.ROLE, body);
        } else {
            Assert.assertFalse(body, body.startsWith("OK-"));
        }
    }
}
