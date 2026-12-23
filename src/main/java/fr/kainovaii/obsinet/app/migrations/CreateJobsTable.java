package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateJobsTable extends Migration
{
    @Override
    public void up()
    {
        createTable("jobs", table -> {
            table.id();
            table.string("title").notNull();
            table.string("status").notNull();
            table.text("log").notNull();
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("jobs");
    }
}
