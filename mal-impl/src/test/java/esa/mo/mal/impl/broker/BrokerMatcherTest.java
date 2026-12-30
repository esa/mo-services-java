/* ----------------------------------------------------------------------------
 * Copyright (C) 2022      European Space Agency
 *                         European Space Operations Centre
 *                         Darmstadt
 *                         Germany
 * ----------------------------------------------------------------------------
 * System                : CCSDS MO MAL Java Implementation
 * ----------------------------------------------------------------------------
 * Licensed under the European Space Agency Public License, Version 2.0
 * You may not use this file except in compliance with the License.
 *
 * Except as expressly set forth in this License, the Software is provided to
 * You on an "as is" basis and without warranties of any kind, including without
 * limitation merchantability, fitness for a particular purpose, absence of
 * defects or errors, accuracy or non-infringement of intellectual property rights.
 * 
 * See the License for the specific language governing permissions and
 * limitations under the License. 
 * ----------------------------------------------------------------------------
 */
package esa.mo.mal.impl.broker;

import java.math.BigInteger;
import java.util.List;
import org.ccsds.moims.mo.mal.structures.Attribute;
import org.ccsds.moims.mo.mal.structures.Blob;
import org.ccsds.moims.mo.mal.structures.Duration;
import org.ccsds.moims.mo.mal.structures.FineTime;
import org.ccsds.moims.mo.mal.structures.Identifier;
import org.ccsds.moims.mo.mal.structures.IdentifierList;
import org.ccsds.moims.mo.mal.structures.Time;
import org.ccsds.moims.mo.mal.structures.UInteger;
import org.ccsds.moims.mo.mal.structures.ULong;
import org.ccsds.moims.mo.mal.structures.UOctet;
import org.ccsds.moims.mo.mal.structures.URI;
import org.ccsds.moims.mo.mal.structures.UShort;
import org.ccsds.moims.mo.mal.structures.Union;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 *
 * @author mansuruddin.khan
 */
public class BrokerMatcherTest {

    public BrokerMatcherTest() {
    }

    @BeforeClass
    public static void setUpClass() {
    }

    @AfterClass
    public static void tearDownClass() {
    }

    @Before
    public void setUp() {
    }

    @After
    public void tearDown() {
    }

    /**
     * Test of domainMatchesWildcardDomain method, of class BrokerMatcher.
     */
    @Test
    public void testDomainMatchesWildcardDomain_1_1() {
        System.out.println("domainMatchesWildcardDomain: both domains are null");
        IdentifierList consumerDomain = null;
        IdentifierList providerDomain = null;
        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_1_2() {
        System.out.println("domainMatchesWildcardDomain: only consumerDomain is null");
        IdentifierList consumerDomain = null;
        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));
        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_1_3() {
        System.out.println("domainMatchesWildcardDomain: only consumerDomain is null");
        IdentifierList consumerDomain = new IdentifierList();
        IdentifierList providerDomain = null;
        consumerDomain.add(new Identifier("spacecraftA"));
        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_2_0() {
        System.out.println("domainMatchesWildcardDomain: spacecraftA and spacecraftA.aocs matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("spacecraftA"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));
        providerDomain.add(new Identifier("aocs"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_2_1() {
        System.out.println("domainMatchesWildcardDomain: *.payload.cameraA.* and spacecraftA.payload.cameraA.tempB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("payload"));
        consumerDomain.add(new Identifier("cameraA"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));
        providerDomain.add(new Identifier("payload"));
        providerDomain.add(new Identifier("cameraA"));
        providerDomain.add(new Identifier("tempB"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_2_2() {
        System.out.println("domainMatchesWildcardDomain: *.payload.cameraA.* and spacecraftB.payload.cameraA.tempB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("payload"));
        consumerDomain.add(new Identifier("cameraA"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftB"));
        providerDomain.add(new Identifier("payload"));
        providerDomain.add(new Identifier("cameraA"));
        providerDomain.add(new Identifier("tempB"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_2_3() {
        System.out.println("domainMatchesWildcardDomain: *.payload.cameraA.* and spacecraftB.payload.cameraB.tempB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("payload"));
        consumerDomain.add(new Identifier("cameraA"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftB"));
        providerDomain.add(new Identifier("payload"));
        providerDomain.add(new Identifier("cameraB"));
        providerDomain.add(new Identifier("tempB"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomai_2_4() {
        System.out.println("domainMatchesWildcardDomain: *.payload.cameraA.* and payload.cameraA matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("payload"));
        consumerDomain.add(new Identifier("cameraA"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("payload"));
        providerDomain.add(new Identifier("cameraA"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_2_5() {
        System.out.println("domainMatchesWildcardDomain: *.payload.cameraA.* and spacecraftB.payload.cameraB.tempB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("payload"));
        consumerDomain.add(new Identifier("cameraA"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("payload"));
        providerDomain.add(new Identifier("cameraB"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_3_1() {
        System.out.println("domainMatchesWildcardDomain: spacecraftA and spacecraftA matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("spacecraftA"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_3_2() {
        System.out.println("domainMatchesWildcardDomain: spacecraftA and spacecraftB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("spacecraftA"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftB"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_3_3() {
        System.out.println("domainMatchesWildcardDomain: spacecraftA.aocs and spacecraftA.aocs matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("spacecraftA"));
        consumerDomain.add(new Identifier("aocs"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));
        providerDomain.add(new Identifier("aocs"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_4_1() {
        System.out.println("domainMatchesWildcardDomain: spacecraftA.payload.* and spacecraftA.payload.cameraA.tempB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("spacecraftA"));
        consumerDomain.add(new Identifier("payload"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));
        providerDomain.add(new Identifier("payload"));
        providerDomain.add(new Identifier("cameraA"));
        providerDomain.add(new Identifier("tempB"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_4_2() {
        System.out.println("domainMatchesWildcardDomain: spacecraftA.* and spacecraftA matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("spacecraftA"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_4_3() {
        System.out.println("domainMatchesWildcardDomain: spacecraftA.* and spacecraftA.aocs matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("spacecraftA"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));
        providerDomain.add(new Identifier("aocs"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_4_4() {
        System.out.println("domainMatchesWildcardDomain: spacecraftA.* and spacecraftA.aocs.thrustA matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("spacecraftA"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));
        providerDomain.add(new Identifier("aocs"));
        providerDomain.add(new Identifier("thrustA"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_4_5() {
        System.out.println("domainMatchesWildcardDomain: spacecraftA.* and spacecraftA.payload matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("spacecraftA"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));
        providerDomain.add(new Identifier("payload"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_4_6() {
        System.out.println("domainMatchesWildcardDomain: spacecraftA.* and spacecraftA.payload.cameraA.tempB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("spacecraftA"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("spacecraftA"));
        providerDomain.add(new Identifier("payload"));
        providerDomain.add(new Identifier("cameraA"));
        providerDomain.add(new Identifier("tempB"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_5_1() {
        System.out.println("domainMatchesWildcardDomain: *.tempB and cameraA.tempB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("tempB"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("cameraA"));
        providerDomain.add(new Identifier("tempB"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_5_2() {
        System.out.println("domainMatchesWildcardDomain: *.tempB and payload.cameraA.tempB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("tempB"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("payload"));
        providerDomain.add(new Identifier("cameraA"));
        providerDomain.add(new Identifier("tempB"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_5_3() {
        System.out.println("domainMatchesWildcardDomain: *.tempA and payload.cameraA.tempB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("tempA"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("payload"));
        providerDomain.add(new Identifier("cameraA"));
        providerDomain.add(new Identifier("tempB"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_5_4() {
        System.out.println("domainMatchesWildcardDomain: *.tempB and tempB matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("tempB"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("tempB"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_5_5() {
        System.out.println("domainMatchesWildcardDomain: *.tempB and tempA matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("tempB"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("tempA"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_1() {
        System.out.println("domainMatchesWildcardDomain: myconstellation.*.obc_1.app_1 and myconstellation.spacecraft_1.obc_1.app_1 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("myconstellation"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("obc_1"));
        consumerDomain.add(new Identifier("app_1"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_1"));
        providerDomain.add(new Identifier("app_1"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_2() {
        System.out.println("domainMatchesWildcardDomain: myconstellation.*.obc_1.app_1 and myconstellation.spacecraft_1.obc_1.app_2 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("myconstellation"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("obc_1"));
        consumerDomain.add(new Identifier("app_1"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_1"));
        providerDomain.add(new Identifier("app_2"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_3() {
        System.out.println("domainMatchesWildcardDomain: myconstellation.*.obc_1.app_1 and myconstellation.spacecraft_1.obc_2.app_1 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("myconstellation"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("obc_1"));
        consumerDomain.add(new Identifier("app_1"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_2"));
        providerDomain.add(new Identifier("app_1"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_4() {
        System.out.println("domainMatchesWildcardDomain: myconstellation.*.*.app_1 and myconstellation.spacecraft_1.obc_2.app_1 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("myconstellation"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("app_1"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_2"));
        providerDomain.add(new Identifier("app_1"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_5() {
        System.out.println("domainMatchesWildcardDomain: myconstellation.*.*.app_1 and myconstellation.spacecraft_1.obc_2.app_2 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("myconstellation"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("app_1"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_2"));
        providerDomain.add(new Identifier("app_2"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_6() {
        System.out.println("domainMatchesWildcardDomain: *.spacecraft_1.*.app_1 and myconstellation.spacecraft_1.obc_2.app_1 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("spacecraft_1"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("app_1"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_2"));
        providerDomain.add(new Identifier("app_1"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_7() {
        System.out.println("domainMatchesWildcardDomain: *.spacecraft_1.*.app_1 and myconstellation.spacecraft_1.obc_2.app_2 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("spacecraft_1"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("app_1"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_2"));
        providerDomain.add(new Identifier("app_2"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_8() {
        System.out.println("domainMatchesWildcardDomain: myconstellation.*.obc_2.* and myconstellation.spacecraft_1.obc_2.app_2 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("myconstellation"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("obc_2"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_2"));
        providerDomain.add(new Identifier("app_2"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_9() {
        System.out.println("domainMatchesWildcardDomain: myconstellation.*.obc_2.* and myconstellation.spacecraft_1.obc_1.app_2 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("myconstellation"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("obc_2"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_1"));
        providerDomain.add(new Identifier("app_2"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_10() {
        System.out.println("domainMatchesWildcardDomain: *.spacecraft_1.*.app_1.* and myconstellation.spacecraft_1.obc_1.app_1.param_1 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("spacecraft_1"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("app_1"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_1"));
        providerDomain.add(new Identifier("app_1"));
        providerDomain.add(new Identifier("param_1"));

        boolean expResult = true;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    @Test
    public void testDomainMatchesWildcardDomain_6_11() {
        System.out.println("domainMatchesWildcardDomain: *.spacecraft_1.*.app_1.* and myconstellation.spacecraft_1.obc_1.app_2.param_1 matching");
        IdentifierList consumerDomain = new IdentifierList();
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("spacecraft_1"));
        consumerDomain.add(new Identifier("*"));
        consumerDomain.add(new Identifier("app_1"));
        consumerDomain.add(new Identifier("*"));

        IdentifierList providerDomain = new IdentifierList();
        providerDomain.add(new Identifier("myconstellation"));
        providerDomain.add(new Identifier("spacecraft_1"));
        providerDomain.add(new Identifier("obc_1"));
        providerDomain.add(new Identifier("app_2"));
        providerDomain.add(new Identifier("param_1"));

        boolean expResult = false;
        boolean result = BrokerMatcher.domainMatchesWildcardDomain(consumerDomain, providerDomain);
        assertEquals(expResult, result);
    }

    /**
     * Returns the given number as a value of each attribute type. The texts are
     * different, because an Identifier, a String and a URI match if they have
     * the same text.
     */
    private static List<Attribute> valuesOfEachType(int number) {
        return List.of(new Blob(new byte[]{(byte) number}), new Union(number == 3), new Duration(number),
                new Union((float) number), new Union((double) number), new Identifier("identifier" + number),
                new Union((byte) number), new UOctet((short) number), new Union((short) number),
                new UShort(number), new Union(number), new UInteger(number), new Union((long) number),
                new ULong(BigInteger.valueOf(number)), new Union("string" + number), new Time(number),
                new FineTime(number), new URI("uri" + number));
    }

    @Test
    public void testMatchKeyValues_ValuesOfDifferentTypesDoNotMatch() {
        List<Attribute> consumerValues = valuesOfEachType(3);
        List<Attribute> providerValues = valuesOfEachType(3);

        for (int i = 0; i < consumerValues.size(); i++) {
            for (int j = 0; j < providerValues.size(); j++) {
                Attribute consumer = consumerValues.get(i);
                Attribute provider = providerValues.get(j);
                assertEquals("Type " + consumer.getTypeId().getSFP() + " with type " + provider.getTypeId().getSFP(),
                        i == j, BrokerMatcher.matchKeyValues(consumer, provider));
            }
        }

        Attribute wrappedNull = new Union((Long) null);
        assertFalse(BrokerMatcher.matchKeyValues(wrappedNull, new UShort(3)));
        assertFalse(BrokerMatcher.matchKeyValues(new UShort(3), wrappedNull));
    }

    @Test
    public void testMatchKeyValues_DifferentValuesDoNotMatch() {
        List<Attribute> consumerValues = valuesOfEachType(3);
        List<Attribute> providerValues = valuesOfEachType(4);

        for (int i = 0; i < consumerValues.size(); i++) {
            assertFalse(consumerValues.get(i) + " with " + providerValues.get(i),
                    BrokerMatcher.matchKeyValues(consumerValues.get(i), providerValues.get(i)));
        }
    }

    @Test
    public void testMatchKeyValues_WildcardsMatchValuesOfAnyType() {
        for (Attribute wildcard : List.of(new Identifier("*"), new Union("*"), new URI("*"), new Union(0L))) {
            assertTrue(BrokerMatcher.matchKeyValues(wildcard, null));

            for (Attribute provider : valuesOfEachType(3)) {
                assertTrue(wildcard + " with " + provider, BrokerMatcher.matchKeyValues(wildcard, provider));
            }
        }
    }

    @Test
    public void testMatchKeyValues_NullOnlyMatchesNull() {
        assertTrue(BrokerMatcher.matchKeyValues(null, null));

        for (Attribute value : valuesOfEachType(3)) {
            assertFalse(BrokerMatcher.matchKeyValues(value, null));
            assertFalse(BrokerMatcher.matchKeyValues(null, value));
        }
    }
}
