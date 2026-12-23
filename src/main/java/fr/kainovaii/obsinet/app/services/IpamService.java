package fr.kainovaii.obsinet.app.services;

import com.obsidian.core.database.DB;
import fr.kainovaii.obsinet.app.models.Block;
import fr.kainovaii.obsinet.app.models.Client;
import fr.kainovaii.obsinet.app.models.Invite;
import fr.kainovaii.obsinet.app.models.Prefix;
import fr.kainovaii.obsinet.app.models.User;
import fr.kainovaii.obsinet.app.net.Cidr6;
import fr.kainovaii.obsinet.app.repository.BlockRepository;
import fr.kainovaii.obsinet.app.repository.ClientRepository;
import fr.kainovaii.obsinet.app.repository.InviteRepository;
import fr.kainovaii.obsinet.app.repository.PrefixRepository;
import fr.kainovaii.obsinet.app.repository.TunnelRepository;
import fr.kainovaii.obsinet.app.repository.UserRepository;
import fr.kainovaii.obsinet.app.traffic.TrafficStore;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

/**
 * Address plan: blocks, assigned prefixes and clients. The database is the source of truth,
 * nothing here talks to a router.
 * Every method throws IllegalArgumentException with a user-facing message when a request is refused.
 */
public class IpamService
{
    /** Slots kept out of automatic assignment, so infrastructure stays at the start of a block. */
    public static final long RESERVED_SLOTS = 16;

    /** Client devices get ::d001 and up in the network of their router, away from what people pick by hand. */
    private static final int FIRST_DEVICE = 0xd001;
    private static final int LAST_DEVICE = 0xdfff;

    private static final int MAX_SPLIT_BITS = 20;
    private static final Object WRITE_LOCK = new Object();

    private final BlockRepository blocks = new BlockRepository();
    private final PrefixRepository prefixes = new PrefixRepository();
    private final ClientRepository clients = new ClientRepository();
    private final TunnelRepository tunnels = new TunnelRepository();
    private final InviteRepository invites = new InviteRepository();
    private final UserRepository users = new UserRepository();

    public List<Block> findBlocks() { return DB.withConnection(blocks::findAll); }

    public List<Client> findClients() { return DB.withConnection(clients::findAll); }

    public List<Prefix> findPrefixes() { return DB.withConnection(prefixes::findAll); }

    /**
     * Next slot automatic assignment would use, or -1 when the block is full.
     */
    public static long nextFreeSlot(long slots, Set<Long> used)
    {
        long start = slots > RESERVED_SLOTS ? RESERVED_SLOTS : 0;
        for (long slot = start; slot < slots; slot++) {
            if (!used.contains(slot)) return slot;
        }
        return -1;
    }

    /**
     * Registers a block that is routed to this network.
     */
    public Block addBlock(String name, String cidrText, int assignLength)
    {
        String label = checkName(name);
        Cidr6 cidr = Cidr6.parse(cidrText);
        if (!cidr.isRoutableSpace()) {
            throw new IllegalArgumentException("Only global unicast (2000::/3) or unique local (fc00::/7) blocks are accepted.");
        }
        if (assignLength <= cidr.length() || assignLength > 64) {
            throw new IllegalArgumentException("The prefix size per client must be smaller than the /" + cidr.length() + " block, down to /64.");
        }
        if (assignLength - cidr.length() > MAX_SPLIT_BITS) {
            throw new IllegalArgumentException("A /" + cidr.length() + " split into /" + assignLength + " is too many prefixes, choose a bigger prefix size per client.");
        }

        return write(() -> {
            for (Block other : blocks.findAll()) {
                if (other.network().overlaps(cidr)) {
                    throw new IllegalArgumentException(cidr + " overlaps " + other.getCidr() + " (" + other.getName() + ").");
                }
            }
            Block block = new Block();
            block.set("name", label);
            block.set("cidr", cidr.toString());
            block.set("assign_length", assignLength);
            block.saveIt();
            return block;
        });
    }

    /**
     * Deletes a block that has no assigned prefix.
     */
    public void deleteBlock(long blockId)
    {
        write(() -> {
            Block block = requireBlock(blockId);
            if (!prefixes.findByBlock(blockId).isEmpty()) {
                throw new IllegalArgumentException("Release every prefix of " + block.getCidr() + " first.");
            }
            block.delete();
            return null;
        });
    }

    /**
     * Assigns a chosen slot to the infrastructure.
     */
    public Prefix assignInfra(long blockId, long slot, String label)
    {
        String checked = checkName(label);
        return write(() -> assign(requireBlock(blockId), slot, checked, null, 0));
    }

    /**
     * Assigns a chosen slot to a client, creating the client if the name is new.
     */
    public Prefix assignClient(long blockId, long slot, String clientName)
    {
        String checked = checkName(clientName);
        return write(() -> {
            Client client = clients.findByName(checked);
            return assign(requireBlock(blockId), slot, checked, client != null ? client : insertClient(checked), 0);
        });
    }

    /**
     * Creates a client and gives it the next free prefix of the block.
     */
    public Prefix createClient(String name, long blockId)
    {
        String checked = checkName(name);
        return write(() -> {
            if (clients.findByName(checked) != null) {
                throw new IllegalArgumentException("A client named " + checked + " already exists.");
            }
            Block block = requireBlock(blockId);
            return assign(block, freeSlot(block), checked, insertClient(checked), 0);
        });
    }

    /**
     * Gives a client one more prefix, in the same block as its first one.
     *
     * @param parentId the router a client device is listed under, or 0 to add a router
     */
    public Prefix addMachine(long clientId, long parentId, String name, int limit)
    {
        String checked = checkName(name);
        return write(() -> {
            Client client = clients.findBy("id", clientId);
            List<Prefix> owned = prefixes.findByClient(clientId);
            if (client == null || owned.isEmpty()) throw new IllegalArgumentException("Ask your operator for a first prefix.");
            if (blocksOf(owned) >= limit) throw new IllegalArgumentException("You can have " + limit + (limit == 1 ? " block" : " blocks") + " at most.");
            if (parentId != 0 && owned.stream().noneMatch(p -> p.getId() == parentId && parentOf(p, owned) == 0)) throw new IllegalArgumentException("Router not found.");
            String label = machineLabel(client.getName(), checked);
            if (owned.stream().anyMatch(p -> machineName(p).equalsIgnoreCase(checked))) throw new IllegalArgumentException("You already have a machine named " + checked + ".");
            Block block = requireBlock(owned.get(0).getBlockId());
            return assign(block, freeSlot(block), label, client, parentId);
        });
    }

    /**
     * Gives a client one more router, in a chosen block.
     */
    public Prefix addRouter(long clientId, long blockId, String name)
    {
        String checked = checkName(name);
        return write(() -> {
            Client client = clients.findBy("id", clientId);
            if (client == null) throw new IllegalArgumentException("Client not found.");
            requireFreeName(checked, prefixes.findByClient(clientId));
            Block block = requireBlock(blockId);
            return assign(block, freeSlot(block), machineLabel(client.getName(), checked), client, 0);
        });
    }

    /**
     * Renames a client, and the label of everything it owns with it.
     */
    public String renameClient(long clientId, String name)
    {
        String checked = checkName(name);
        return write(() -> {
            Client client = clients.findBy("id", clientId);
            if (client == null) throw new IllegalArgumentException("Client not found.");
            String old = client.getName();
            if (checked.equals(old)) return checked;
            if (clients.findByName(checked) != null) throw new IllegalArgumentException("A client named " + checked + " already exists.");
            List<Prefix> owned = prefixes.findByClient(clientId);
            if (owned.stream().anyMatch(p -> p.getLabel().equals(old))) {
                requireFreeName(checked, owned.stream().filter(p -> !p.getLabel().equals(old)).toList());
            }
            for (Prefix p : owned) {
                p.set("label", p.getLabel().startsWith(old + " / ") ? machineLabel(checked, machineName(p)) : checked);
                p.saveIt();
            }
            client.set("name", checked);
            client.saveIt();
            return checked;
        });
    }

    /**
     * Renames a router or a device.
     */
    public String renameMachine(long prefixId, String name)
    {
        String checked = checkName(name);
        return write(() -> {
            Prefix prefix = prefixes.findBy("id", prefixId);
            if (prefix == null || prefix.isInfra()) throw new IllegalArgumentException("Prefix not found.");
            List<Prefix> owned = prefixes.findByClient(prefix.getClientId());
            requireFreeName(checked, owned.stream().filter(p -> p.getId() != prefixId).toList());
            // Old rows tell a router from a device by their label, so the answer is written down before it changes.
            prefix.set("parent_id", parentOf(prefix, owned));
            prefix.set("label", machineLabel(clients.findBy("id", prefix.getClientId()).getName(), checked));
            prefix.saveIt();
            return checked;
        });
    }

    /**
     * Client a prefix belongs to, or 0.
     */
    public long clientOf(long prefixId)
    {
        return findPrefixes().stream().filter(p -> p.getId() == prefixId && !p.isInfra()).mapToLong(Prefix::getClientId).findFirst().orElse(0);
    }

    private static void requireFreeName(String name, List<Prefix> others)
    {
        if (others.stream().anyMatch(p -> machineName(p).equalsIgnoreCase(name))) throw new IllegalArgumentException("This client already has a machine named " + name + ".");
    }

    /**
     * Gives a client device one address inside the network of its router. It takes no block.
     */
    public Prefix addDevice(long clientId, long routerId, String name, int limit)
    {
        String checked = checkName(name);
        return write(() -> {
            Client client = clients.findBy("id", clientId);
            List<Prefix> owned = prefixes.findByClient(clientId);
            Prefix router = owned.stream().filter(p -> p.getId() == routerId && parentOf(p, owned) == 0).findFirst().orElse(null);
            if (client == null || router == null) throw new IllegalArgumentException("Router not found.");
            if (owned.stream().filter(Prefix::isAddress).count() >= limit) throw new IllegalArgumentException("You can have " + limit + " single-address devices at most.");
            if (owned.stream().anyMatch(p -> machineName(p).equalsIgnoreCase(checked))) throw new IllegalArgumentException("You already have a machine named " + checked + ".");

            Cidr6 network = Cidr6.parse(router.getCidr()).child(0, 64);
            Set<String> used = owned.stream().map(Prefix::getCidr).collect(Collectors.toSet());
            String cidr = null;
            for (int i = FIRST_DEVICE; i <= LAST_DEVICE && cidr == null; i++) {
                String candidate = network.address(i) + "/128";
                if (!used.contains(candidate)) cidr = candidate;
            }
            if (cidr == null) throw new IllegalArgumentException("No free address left in " + network + ".");
            return insert(requireBlock(router.getBlockId()), router.getSlot(), cidr, machineLabel(client.getName(), checked), client, routerId);
        });
    }

    /**
     * How many of these prefixes are whole blocks, single addresses left out.
     */
    public static long blocksOf(List<Prefix> prefixes) { return prefixes.stream().filter(p -> !p.isAddress()).count(); }

    /**
     * Router a prefix is listed under, or 0 when it is a router itself.
     * A prefix whose router is gone counts as a router, so it never disappears from the pages.
     *
     * @param owned every prefix of the same client
     */
    public static long parentOf(Prefix prefix, List<Prefix> owned)
    {
        long parent = prefix.getParentId();
        if (parent < 0) {
            long first = owned.stream().mapToLong(Prefix::getId).min().orElse(0);
            parent = prefix.getLabel().contains(" / ") && prefix.getId() != first ? first : 0;
        }
        long wanted = parent;
        return owned.stream().anyMatch(p -> p.getId() == wanted) ? parent : 0;
    }

    /**
     * Label of a prefix the client added, so the admin still sees whose it is.
     */
    public static String machineLabel(String client, String machine) { return client + " / " + machine; }

    /**
     * Gives a prefix back to its block. The client is kept.
     */
    public String release(long prefixId)
    {
        return write(() -> {
            Prefix prefix = prefixes.findBy("id", prefixId);
            if (prefix == null) throw new IllegalArgumentException("Prefix not found.");
            requireNoTunnel(prefix);
            List<Prefix> owned = prefix.isInfra() ? List.of() : prefixes.findByClient(prefix.getClientId());
            if (owned.stream().anyMatch(p -> parentOf(p, owned) == prefixId)) throw new IllegalArgumentException("Remove its client devices first.");
            String cidr = prefix.getCidr();
            TrafficStore.forget(prefixId);
            prefix.delete();
            return cidr;
        });
    }

    /**
     * Deletes a client with its account, and releases all of its prefixes.
     */
    public String deleteClient(long clientId)
    {
        return write(() -> {
            Client client = clients.findBy("id", clientId);
            if (client == null) throw new IllegalArgumentException("Client not found.");
            String name = client.getName();
            List<Prefix> owned = prefixes.findByClient(clientId);
            owned.forEach(this::requireNoTunnel);
            for (Prefix p : owned) {
                TrafficStore.forget(p.getId());
                p.delete();
            }
            User account = users.findByClient(clientId);
            if (account != null) account.delete();
            Invite invite = invites.findByClient(clientId);
            if (invite != null) invite.delete();
            client.delete();
            return name;
        });
    }

    private Prefix assign(Block block, long slot, String label, Client client, long parentId)
    {
        String cidr = block.network().child(slot, block.getAssignLength()).toString();
        if (prefixes.findBy("cidr", cidr) != null) {
            throw new IllegalArgumentException(cidr + " is already assigned.");
        }
        return insert(block, slot, cidr, label, client, parentId);
    }

    private static Prefix insert(Block block, long slot, String cidr, String label, Client client, long parentId)
    {
        Prefix prefix = new Prefix();
        prefix.set("block_id", block.getId());
        prefix.set("slot", slot);
        prefix.set("cidr", cidr);
        prefix.set("label", label);
        prefix.set("parent_id", parentId);
        if (client != null) prefix.set("client_id", client.getId());
        prefix.saveIt();
        return prefix;
    }

    /**
     * Name of a prefix as its client knows it.
     */
    public static String machineName(Prefix prefix)
    {
        String label = prefix.getLabel();
        int cut = label.lastIndexOf(" / ");
        return cut < 0 ? label : label.substring(cut + 3);
    }

    private long freeSlot(Block block)
    {
        Set<Long> used = new HashSet<>();
        for (Prefix p : prefixes.findByBlock(block.getId())) used.add(p.getSlot());
        long slot = nextFreeSlot(block.slots(), used);
        if (slot < 0) throw new IllegalArgumentException("No free prefix left in " + block.getCidr() + ".");
        return slot;
    }

    private Client insertClient(String name)
    {
        Client client = new Client();
        client.set("name", name);
        client.saveIt();
        return client;
    }

    private Block requireBlock(long id)
    {
        Block block = blocks.findBy("id", id);
        if (block == null) throw new IllegalArgumentException("Block not found.");
        return block;
    }

    private void requireNoTunnel(Prefix prefix)
    {
        if (tunnels.findByPrefix(prefix.getId()) != null) {
            throw new IllegalArgumentException("Remove the tunnel of " + prefix.getCidr() + " first.");
        }
    }

    private static String checkName(String name)
    {
        String t = name == null ? "" : name.trim();
        if (!t.matches("[A-Za-z0-9][A-Za-z0-9 ._-]{0,47}")) {
            throw new IllegalArgumentException("Name: 1-48 chars (letters, digits, space . _ -), starting with a letter or digit.");
        }
        return t;
    }

    /**
     * One writer at a time, in a transaction. DB wraps exceptions, so refusals are unwrapped here.
     */
    private static <T> T write(Callable<T> task)
    {
        synchronized (WRITE_LOCK) {
            try {
                return DB.withTransaction(task);
            } catch (RuntimeException e) {
                if (e.getCause() instanceof IllegalArgumentException refused) throw refused;
                throw e;
            }
        }
    }
}
