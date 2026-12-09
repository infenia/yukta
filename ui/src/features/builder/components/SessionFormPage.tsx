// SPDX-License-Identifier: Apache-2.0
// SPDX-FileCopyrightText: 2026 Infenia Private Limited

import { RequirePermission } from '@/components/common/RequirePermission';
import { Input } from '@/components/ui/input';
import { textareaFieldClassName } from '@/components/ui/native-select';
import { Button, buttonVariants } from '@/components/ui/button';
import { Tip } from '@/components/ui/tooltip';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useState, type ReactNode } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import { cn } from '@/lib/utils';
import { CodeBlock } from '@/components/common/CodeBlock';
import { toCommand, type CommandFormat } from '@/lib/commandEquivalents';
import { InlineError } from '@/components/common/InlineError';
import { StateMessage } from '@/components/common/StateMessage';
import { TagEditor } from '@/components/common/TagEditor';
import { SupervisorPicker } from '@/features/supervisors/components/SupervisorPicker';
import type { SupervisorRef } from '@/features/supervisors/types';
import { supervisorProblems } from '@/features/supervisors/lib/supervisorProblems';
import {
  toRows,
  toTags,
  type TagRow,
} from '../../../components/common/TagEditor.helpers';
import { PageHeader } from '@/components/layout/PageHeader';
import { ApiError } from '@/lib/apiClient';
import { Tabs, type TabItem } from '@/components/ui/tabs';
import { toWire, checkProjectPath, getSessionDraft, saveSession } from '../api';
import type { SessionDraft, TemplateDetail } from '../types';
import { newSession, slugify, templatePath } from './SessionFormPage.helpers';
import { TemplateGallery } from './TemplateGallery';
import { errorDetail, isNotFound } from '@/lib/apiClient';

const FORMATS: readonly TabItem<CommandFormat>[] = [
  { id: 'mcp', label: 'MCP' },
  { id: 'curl', label: 'curl' },
  { id: 'cli', label: 'CLI' },
];

/** The session this form would create, as an MCP call, curl or the CLI; it updates as you type. */
function ScriptedPanel({ session }: { session: SessionDraft }) {
  const [format, setFormat] = useState<CommandFormat>('mcp');
  return (
    <section
      aria-labelledby="scripted-heading"
      className="flex min-w-0 flex-col gap-2 lg:sticky lg:top-18 lg:h-[calc(100dvh-16.5rem)] lg:self-start"
    >
      <h2 id="scripted-heading" className="text-label-md text-on-surface">
        Same thing, scripted
      </h2>
      <Tabs
        items={FORMATS}
        value={format}
        onChange={setFormat}
        ariaLabel="Command format"
        variant="soft"
      />
      {/* On wide screens the command fills the height left under the tabs; the code scrolls inside. */}
      <div className="lg:min-h-0 lg:flex-1 lg:[&_pre]:h-full lg:[&_pre]:max-h-none lg:[&>div]:h-full">
        <CodeBlock
          label="command"
          code={toCommand(
            format,
            { kind: 'createSession', session: toWire(session) },
            window.location.origin
          )}
        />
      </div>
      <p className="text-body-sm text-on-surface-variant">
        Updates as you type. Agents can create the same session through the
        Yukta MCP server.
      </p>
    </section>
  );
}

type Fields = {
  sessionId: string;
  name: string;
  description: string;
  initiator: string;
  projectPath: string;
};

function errorText(e: unknown): string {
  // fetchApi only throws Error subclasses
  return e instanceof ApiError && e.fieldErrors?.length
    ? e.fieldErrors.map((f) => `${f.field}: ${f.message}`).join('; ')
    : (e as Error).message;
}

/** Create a session, or edit the metadata and tags of one (`/sessions/:sessionId/edit`). */
export function SessionFormPage() {
  const { sessionId } = useParams();
  return sessionId ? <EditSession sessionId={sessionId} /> : <NewSession />;
}

/** Step 1 picks a start (blank or a template); step 2 is the form, filled from it. */
function NewSession() {
  // undefined: still choosing; null: blank
  const [start, setStart] = useState<TemplateDetail | null | undefined>();
  if (start === undefined) {
    return (
      <div className="bg-background flex flex-1 flex-col gap-0">
        <NewSessionHeader
          withImport
          description="Choose a start. A template is a working example pipeline you can change after creating it."
        />
        <div className="px-4 pb-8 sm:px-6">
          <TemplateGallery onPick={(template) => setStart(template ?? null)} />
        </div>
      </div>
    );
  }
  return <SessionForm template={start ?? undefined} />;
}

/**
 * The header of the New session pages, on the Sessions page's hero backdrop. Import is here, not
 * on the list, and only while choosing a start: once a template is picked it no longer applies.
 */
function NewSessionHeader({
  description,
  withImport = false,
}: {
  description: string;
  withImport?: boolean;
}) {
  return (
    <div className="relative isolate px-4 pt-6 sm:px-6">
      <PageHeader
        backdrop
        title="New session"
        description={description}
        actions={
          withImport && (
            <Tip label="Import session">
              <Link
                to="/sessions/import"
                aria-label="Import session"
                className={buttonVariants({ variant: 'outline', size: 'icon' })}
              >
                <span
                  aria-hidden="true"
                  className="material-symbols-outlined text-base"
                >
                  upload
                </span>
              </Link>
            </Tip>
          )
        }
      />
    </div>
  );
}

function EditSession({ sessionId }: { sessionId: string }) {
  const draft = useQuery({
    queryKey: ['session-draft', sessionId],
    queryFn: () => getSessionDraft(sessionId),
    gcTime: 0,
  });
  if (draft.isPending) {
    return <StateMessage tone="loading" title="Loading…" />;
  }
  if (draft.isError) {
    return (
      <StateMessage
        tone="error"
        title={
          isNotFound(draft.error)
            ? 'There is no such session'
            : 'Failed to load the session'
        }
        onRetry={() => void draft.refetch()}
      >
        {errorDetail(draft.error)}
      </StateMessage>
    );
  }
  return <SessionForm loaded={draft.data} />;
}

/** The form for a new session, or for `loaded` (whose workflows are kept as they are). */
function SessionForm({
  loaded,
  template,
}: {
  loaded?: SessionDraft;
  template?: TemplateDetail;
}) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [fields, setFields] = useState<Fields>({
    sessionId: loaded?.sessionId ?? (template ? `${template.id}-1` : ''),
    name: loaded?.name ?? template?.title ?? '',
    description: loaded?.description ?? template?.summary ?? '',
    initiator: loaded?.initiator ?? 'ui',
    projectPath: loaded?.projectPath ?? templatePath(template),
  });
  const [supervisors, setSupervisors] = useState<SupervisorRef[]>(
    loaded?.assignments ?? template?.session.assignments ?? []
  );
  const [rows, setRows] = useState<TagRow[]>(
    toRows(loaded?.tags ?? template?.session.tags ?? {})
  );
  // A new session's ID follows its name until the ID is edited by hand.
  const [idEdited, setIdEdited] = useState(template !== undefined);
  // What the session looked like when the page loaded; a difference at save time is a change by someone else.
  const [seen, setSeen] = useState(loaded ? JSON.stringify(loaded) : null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [supervisorErrors, setSupervisorErrors] = useState<string[]>([]);
  // The working directory last left (on blur), looked up on the server; a failed lookup says nothing
  const [checkedPath, setCheckedPath] = useState(fields.projectPath.trim());
  const pathCheck = useQuery({
    queryKey: ['project-path', checkedPath],
    queryFn: () => checkProjectPath(checkedPath),
    enabled: checkedPath !== '',
    retry: false,
  });
  const found = pathCheck.data;
  const pathProblem =
    found && !found.directory && checkedPath === fields.projectPath.trim() ? (
      found.exists ? (
        <>
          <code>{checkedPath}</code> is a file, not a directory.
        </>
      ) : (
        <>
          The server can't find <code>{checkedPath}</code>. Use an absolute path
          on the server, not on your machine.
        </>
      )
    ) : null;

  const submit = async (event: { preventDefault(): void }) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    setSupervisorErrors([]);
    let created: SessionDraft | undefined;
    let first: string | undefined;
    try {
      const metadata = {
        ...fields,
        tags: toTags(rows),
        // sent when there are some, or when removing the last ones from a stored session
        ...(supervisors.length > 0 || loaded?.assignments
          ? { assignments: supervisors }
          : {}),
      };
      if (loaded) {
        const current = await getSessionDraft(loaded.sessionId);
        if (JSON.stringify(current) !== seen) {
          setSeen(JSON.stringify(current));
          setError(
            'This session changed since you opened it. Save again to keep your edits on top of the new version.'
          );
          setBusy(false);
          return;
        }
        await saveSession({
          ...current,
          ...metadata,
          workflows: current.workflows,
        });
      } else {
        created = newSession(fields, metadata.tags, template, supervisors);
        await saveSession(created);
        // A template is there to be run: open its first workflow. A blank start opens the starter's editor.
        first = template ? Object.keys(created.workflows)[0] : undefined;
      }
      await queryClient.invalidateQueries({ queryKey: ['sessions'] });
      const sessionPath = `/sessions/${encodeURIComponent(fields.sessionId)}`;
      navigate(
        loaded
          ? sessionPath
          : first
            ? `${sessionPath}/workflow/${encodeURIComponent(first)}`
            : `${sessionPath}/workflow/main/edit`
      );
    } catch (e) {
      setSupervisorErrors(supervisorProblems(e));
      setError(errorText(e));
      setBusy(false);
    }
  };

  const change = (key: keyof Fields, value: string) => {
    if (key === 'sessionId') setIdEdited(true);
    const follows = key === 'name' && !loaded && !idEdited;
    setFields({
      ...fields,
      [key]: value,
      ...(follows ? { sessionId: slugify(value) } : {}),
    });
  };

  const field = (
    key: keyof Fields,
    label: string,
    hint?: string,
    problem?: ReactNode,
    multiline = false
  ) => (
    <div className="flex flex-col gap-1">
      <label htmlFor={`s-${key}`} className="text-label-md text-on-surface">
        {label}
      </label>
      {multiline ? (
        // grows with the text (field-sizing) up to a limit, then scrolls; the handle resizes it
        <textarea
          id={`s-${key}`}
          required
          rows={3}
          value={fields[key]}
          onChange={(event) => change(key, event.target.value)}
          className={cn(
            textareaFieldClassName,
            'field-sizing-content max-h-64 min-h-24 resize-y'
          )}
        />
      ) : (
        <Input
          id={`s-${key}`}
          required
          readOnly={loaded !== undefined && key === 'sessionId'}
          aria-describedby={hint ? `s-${key}-hint` : undefined}
          aria-invalid={problem ? true : undefined}
          value={fields[key]}
          onChange={(event) => change(key, event.target.value)}
          onBlur={
            key === 'projectPath'
              ? (event) => setCheckedPath(event.target.value.trim())
              : undefined
          }
        />
      )}
      {problem ? (
        <span
          id={`s-${key}-hint`}
          className="text-body-sm text-error flex items-start gap-1"
        >
          <span
            aria-hidden="true"
            className="material-symbols-outlined text-base"
          >
            error
          </span>
          <span>{problem}</span>
        </span>
      ) : (
        hint && (
          <span
            id={`s-${key}-hint`}
            className="text-body-sm text-on-surface-variant"
          >
            {hint}
          </span>
        )
      )}
    </div>
  );

  const form = (
    <form onSubmit={submit} className="flex min-w-0 flex-col gap-4">
      {field('name', 'Name')}
      {field(
        'sessionId',
        'Session ID',
        loaded
          ? "Used in URLs, the CLI and MCP calls; it can't be changed."
          : "Made from the name. Used in URLs, the CLI and MCP calls, and can't be changed later."
      )}
      {field('description', 'Description', undefined, undefined, true)}
      {field(
        'projectPath',
        'Working directory',
        'Absolute path on the server, not on your machine',
        pathProblem
      )}
      {field('initiator', 'Initiator', 'Who or what starts its runs')}
      <TagEditor rows={rows} onChange={setRows} />
      <section className="flex flex-col gap-2">
        <h2 className="text-label-md text-on-surface">Supervisors</h2>
        <p className="text-body-sm text-on-surface-variant">
          Attached to the whole session when it is saved.
        </p>
        <SupervisorPicker
          value={supervisors}
          onChange={setSupervisors}
          errors={supervisorErrors}
        />
      </section>
      <InlineError message={error} />
      <div className="flex justify-end gap-2">
        <Button
          type="button"
          variant="ghost"
          onClick={() =>
            navigate(
              loaded
                ? `/sessions/${encodeURIComponent(loaded.sessionId)}`
                : '/sessions'
            )
          }
        >
          Cancel
        </Button>
        <RequirePermission perm="editSessions">
          <Button type="submit" disabled={busy}>
            {!loaded && (
              <span
                aria-hidden="true"
                className="material-symbols-outlined text-base"
              >
                add
              </span>
            )}
            {loaded ? 'Save' : 'Create session'}
          </Button>
        </RequirePermission>
      </div>
    </form>
  );

  if (loaded) {
    return (
      <div className="mx-auto flex w-full max-w-xl flex-col gap-4 px-4 py-6 sm:px-6">
        <PageHeader title={`Edit ${loaded.sessionId}`} />
        {form}
      </div>
    );
  }
  return (
    <div className="bg-background flex flex-1 flex-col gap-0">
      <NewSessionHeader description="A session groups related workflows and their runs. You add workflows after creating it." />
      <div className="grid gap-8 px-4 pb-8 sm:px-6 lg:grid-cols-2">
        {form}
        <ScriptedPanel
          session={newSession(fields, toTags(rows), template, supervisors)}
        />
      </div>
    </div>
  );
}
