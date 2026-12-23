package fr.kainovaii.obsinet.app.services;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JobLogTest
{
    @Test
    void findsTheJobsOfOneClientOnly()
    {
        assertTrue(JobLog.concerns("Create tunnel bob", "bob"));
        assertTrue(JobLog.concerns("Close inbound for bob / vps", "bob"));
        assertFalse(JobLog.concerns("Create tunnel big bob", "bob"));
        assertFalse(JobLog.concerns("Create tunnel bobby", "bob"));
        assertFalse(JobLog.concerns("New key for alice / bob", "bob"));
    }
}
