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
package org.apache.catalina.authenticator;

import org.junit.Assert;
import org.junit.Test;

import org.apache.catalina.session.StandardManager;
import org.apache.catalina.session.StandardSession;
import org.apache.tomcat.unittest.TesterContext;

/*
 * Tests that the redirect issued after a successful FORM login can not be a
 * protocol relative URL (CVE-2023-41080).
 */
public class TestFormAuthenticatorRedirect {

    @Test
    public void testProtocolRelativeRedirect01() {
        doTest("//evil.example.com/foo", null, "/evil.example.com/foo");
    }


    @Test
    public void testProtocolRelativeRedirect02() {
        doTest("///evil.example.com/foo", "a=b", "/evil.example.com/foo?a=b");
    }


    /*
     * Browsers treat \ as / so a leading \ must not result in a protocol
     * relative redirect either.
     */
    @Test
    public void testProtocolRelativeRedirectBackslash01() {
        doTest("/\\evil.example.com/foo", null, "/evil.example.com/foo");
    }


    @Test
    public void testProtocolRelativeRedirectBackslash02() {
        doTest("\\\\evil.example.com/foo", "a=b", "/evil.example.com/foo?a=b");
    }


    @Test
    public void testProtocolRelativeRedirectBackslash03() {
        doTest("//\\/\\evil.example.com/foo", null, "/evil.example.com/foo");
    }


    @Test
    public void testNormalRedirect() {
        doTest("/app/protected", "a=b", "/app/protected?a=b");
    }


    @Test
    public void testRootRedirect() {
        doTest("/", null, "/");
    }


    private void doTest(String requestURI, String queryString, String expected) {
        StandardManager manager = new StandardManager();
        manager.setContext(new TesterContext());
        StandardSession session = new StandardSession(manager);

        SavedRequest saved = new SavedRequest();
        saved.setRequestURI(requestURI);
        saved.setQueryString(queryString);
        session.setNote(Constants.FORM_REQUEST_NOTE, saved);

        String redirect = new FormAuthenticator().savedRequestURL(session);
        Assert.assertEquals(expected, redirect);
        Assert.assertFalse(redirect.startsWith("//"));
        Assert.assertFalse(redirect.startsWith("/\\"));
        Assert.assertFalse(redirect.startsWith("\\"));
    }
}
