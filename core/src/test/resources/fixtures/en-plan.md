---
title: Rollout plan
owner: platform team
---
# Rollout plan

The rollout starts in March. Every team migrates in one weekend. Support stays on call.

## Phases

1. **Pilot** with two teams, e.g. billing and search.
2. *Staged* rollout, i.e. one team per week.
3. Clean-up: remove the `legacy_flag` and the old v2.0.1 client.

> Note: the dashboard at https://status.example.com/rollout shows progress.
> It refreshes every 5 minutes.

See [the migration guide. It has examples](https://example.com/guide "Guide") before you start.
Dr. Smith signs off on No. 3 vs. No. 4 (cf. Sec. 2).

| Team | Week | Owner |
|------|------|-------|
| Billing | 1 | Ana |
| Search | 2 | Bo |

```bash
./migrate --team billing
./migrate --verify

./migrate --cleanup
```

![Architecture diagram](diagram.png)

Inline image ![icon](icon.png) and an autolink <https://example.com/x> end here.
A line with a hard break  
continues here. And a backslash break\
continues too.

---

Final remarks: ~~old plan~~ new plan. Done!
