package fr.kainovaii.obsinet.app.migrations;

import com.obsidian.core.database.Migration;

public class UpdatePrefixesAddParent extends Migration
{
    @Override
    public void up()
    {
        addColumn("prefixes", "parent_id", "INTEGER NOT NULL DEFAULT -1");
    }

    @Override
    public void down()
    {
        dropColumn("prefixes", "parent_id");
    }
}
