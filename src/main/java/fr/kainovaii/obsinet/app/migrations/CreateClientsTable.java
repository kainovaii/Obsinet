package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class CreateClientsTable extends Migration
{
    @Override
    public void up()
    {
        createTable("clients", table -> {
            table.id();
            table.string("name").notNull().unique();
            table.timestamps();
        });
    }

    @Override
    public void down()
    {
        dropTable("clients");
    }
}
